# !/usr/bin/env python3
"""JIDE 打包流水线：aapt2 -> javac -> D8/L8 -> 打包 -> 签名。"""
import argparse
import datetime
import glob
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import sys
import zipfile

from build_cache import StageCache, acquire_lock, publish_pair, snapshot


def reset(path):
    if path.is_dir():
        shutil.rmtree(path)
    elif path.exists():
        path.unlink()
    path.mkdir(parents=True)


def check_zip(path):
    with zipfile.ZipFile(path) as archive:
        if archive.testzip() is not None:
            raise RuntimeError('Invalid ZIP output: ' + str(path))


def classes(directory):
    return sorted(directory.rglob('*.class'))


def check_classes(directory):
    files = classes(directory)
    if not files or any(p.read_bytes()[:4] != b'\xca\xfe\xba\xbe' for p in files):
        raise RuntimeError('Missing or invalid class outputs: ' + str(directory))

def check_dex(directory):
    files = sorted(directory.glob('classes*.dex'))
    if not files or files[0].name != 'classes.dex':
        raise RuntimeError('D8 produced no primary DEX: ' + str(directory))
    for path in files:
        data = path.read_bytes()
        if len(data) < 112 or not data.startswith(b'dex\n') or struct.unpack_from('<I', data, 32)[0] != len(data):
            raise RuntimeError('Invalid DEX output: ' + str(path))


def add_zip(archive, name, data):
    item = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
    item.compress_type = zipfile.ZIP_DEFLATED
    item.external_attr = 0o644 << 16
    archive.writestr(item, data)


def add_jdt_resources(archive, libraries):
    # Eclipse bundle metadata shares root filenames across jars. Keep it under
    # each library's name; package-qualified ResourceBundle files stay at their
    # runtime paths. Jar signatures describe the original jars, not this APK.
    for library in libraries:
        with zipfile.ZipFile(library) as resources:
            for name in sorted(resources.namelist()):
                if name.endswith(('.class', '/')):
                    continue
                if name == 'about.html' or name.startswith('about_files/') or (name.startswith('META-INF/') and any(
                        token in name.upper() for token in ('LICENSE', 'NOTICE', 'COPYING'))):
                    target = 'assets/jdt-licenses/' + library.stem + '/' + (
                        name if name.startswith('about_files/') else name.rsplit('/', 1)[-1])
                elif name.startswith('META-INF/services/'):
                    target = name
                elif name.startswith('META-INF/'):
                    continue
                elif '/' not in name:
                    target = 'assets/jdt-metadata/' + library.stem + '/' + name
                else:
                    target = name
                add_zip(archive, target, resources.read(name))


def fix_windows_asset_names(path):
    """修正 Windows 版 aapt2 的资产条目名。

    POSIX 的 aapt2 写 `assets/fonts/X.ttf`，Windows 版用平台分隔符写
    `assets/fonts\\X.ttf`（目录部分用 `/`，最后一段用 `\\`）。Android 的
    AssetManager 按条目名取资产，子目录里的资产（字体、许可证、模板）会因为名字里
    带反斜杠全部找不到，等于把这些文件弄丢。

    `\\` 与 `/` 都是 1 字节，因此原地改本地文件头与中央目录的名字字段即可，其余字节
    （压缩数据、时间戳、顺序）与 aapt2 的原始输出完全一致。只在 Windows 上调用。
    """
    path = Path(path)
    data = bytearray(path.read_bytes())
    fields = []
    with zipfile.ZipFile(path) as archive:
        for info in archive.infolist():
            fields.append((info.header_offset + 30,
                           struct.unpack_from('<H', data, info.header_offset + 26)[0]))
    end = data.rfind(b'PK\x05\x06')
    if end < 0:
        raise RuntimeError('Not a ZIP archive: ' + str(path))
    position = struct.unpack_from('<I', data, end + 16)[0]
    while data[position:position + 4] == b'PK\x01\x02':
        name_length = struct.unpack_from('<H', data, position + 28)[0]
        extra_length = struct.unpack_from('<H', data, position + 30)[0]
        comment_length = struct.unpack_from('<H', data, position + 32)[0]
        fields.append((position + 46, name_length))
        position += 46 + name_length + extra_length + comment_length
    changed = 0
    for start, length in fields:
        for index in range(start, start + length):
            if data[index] == 0x5C:
                data[index] = 0x2F
                changed += 1
    if changed:
        path.write_bytes(bytes(data))


def main():
    parser = argparse.ArgumentParser()
    for key in ('project', 'android', 'aapt2', 'signer', 'key', 'cert', 'core-jdk', 'extras-jdk'):
        parser.add_argument('--' + key, required=True)
    parser.add_argument('--clean', action='store_true')
    args = parser.parse_args()
    for key in ('project', 'android', 'signer', 'key', 'cert', 'core_jdk', 'extras_jdk'):
        setattr(args, key, str(Path(getattr(args, key)).resolve()))
    # The lock is outside .build so --clean cannot remove a running build's lock.
    with acquire_lock(Path(args.project).resolve() / '.jide-build.lock'):
        build(args)


def build(args):
    root = Path(args.project).resolve()
    work = root / '.build'
    if args.clean and work.exists():
        shutil.rmtree(work)
    work.mkdir(parents=True, exist_ok=True)
    sdk, core_jdk, extras_jdk = Path(args.android), Path(args.core_jdk), Path(args.extras_jdk)
    libs = [root / 'libs' / name for name in ('ecj.jar', 'd8-full.jar', 'java-se-extras.jar')]
    git_libs = [root / 'libs/git' / name for name in
                ('jgit.jar', 'javaewah.jar', 'slf4j-api.jar', 'slf4j-nop.jar')]
    jdt_libs = sorted((root / 'libs/jdt').glob('*.jar'))
    if not jdt_libs:
        raise RuntimeError('Missing JDT formatter runtime jars: ' + str(root / 'libs/jdt'))
    libs += git_libs + jdt_libs
    desugar_dir = root / 'libs/desugar'
    desugar_config = desugar_dir / 'desugar.json'
    desugar_libs = [desugar_dir / ('desugar_jdk_libs' + suffix + '-2.0.4.jar')
                   for suffix in ('', '_configuration')]
    for library in [desugar_config] + desugar_libs:
        if not library.is_file():
            raise RuntimeError('Missing core-library desugaring input: ' + str(library))
    assets = root / 'assets'
    temporary = Path(os.environ.get('TMPDIR', str(work / 'tmp')))
    temporary.mkdir(parents=True, exist_ok=True)
    environment = dict(os.environ, TMPDIR=str(temporary))
    java = ['java', '-XX:-UsePerfData', '-Djava.io.tmpdir=' + str(temporary)]
    javac = ['javac', '-J-XX:-UsePerfData', '-J-Djava.io.tmpdir=' + str(temporary),
             '--release', '8', '-encoding', 'UTF-8', '-nowarn']

    def run(arguments, cwd=root):
        subprocess.run([str(a) for a in arguments], cwd=cwd, env=environment, check=True)

    tool_paths = [Path(shutil.which(name)).resolve() for name in ('java', 'javac', 'jar', 'python3')]
    runtime = []
    for binary in tool_paths[:3]:
        for path in (binary.parent.parent / 'release', binary.parent.parent / 'lib/modules',
                     binary.parent.parent / 'lib/server/libjvm.so'):
            if path.exists() and path not in runtime:
                runtime.append(path)
    aapt = Path(shutil.which(args.aapt2) or args.aapt2).resolve()
    sources = [root / 'src', root / 'shim', root / 'extras-compat', root / 'tools/stubs', sdk, libs[0], libs[1],
               root / 'build.py', Path(__file__), root / 'tools/build_cache.py',
               root / 'tools/build-java-core.py', root / 'tools/build-java-api.py',
               root / 'tools/build-java-se-extras.py', core_jdk / 'jmods', extras_jdk / 'jmods',
               Path(args.key), Path(args.cert), Path(args.signer), aapt] + [root / 'libs/git', root / 'libs/jdt', desugar_dir] + tool_paths + runtime
    generated_assets = {'java-core.jar', 'java-core.stamp', 'java-stubs.jar', 'java-stubs.stamp'} | {f'java-api-{level}.{ext}' for level in (8, 11, 17) for ext in ('jar', 'stamp')}
    def user_assets():
        return [p for p in sorted(assets.rglob('*')) if p.is_file()
                and p.relative_to(assets).as_posix() not in generated_assets]
    def platform_runtime():
        return sorted(Path(p) for p in glob.glob('/apex/*/javalib/*.jar')
                      + glob.glob('/system/framework/*.jar'))
    stable_inputs = snapshot(sources + user_assets() + platform_runtime())
    identity = {'version': 1, 'implementation': snapshot([root / 'build.py', Path(__file__),
                root / 'tools/build_cache.py']), 'environment': {
        name: re.sub(r'(?:^|\s)-Djava\.io\.tmpdir=\S+|(?:^|\s)-XX:-UsePerfData', '',
                     environment.get(name, '')).strip()
        for name in ('JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS',
                     'JDK_JAVAC_OPTIONS', 'JAVA_HOME', 'LANG', 'LC_ALL')}}
    cache = StageCache(work / 'cache', work / 'build-report.json', identity)
    java_inputs = tool_paths[:3] + runtime

    def stage(name, inputs, outputs, recipe, action, validate=None):
        return cache.run(name, inputs, outputs, recipe, action, validate)

    def resource_compile():
        reset(work / 'flat')
        run([aapt, 'compile', '--dir', '.', '-o', work / 'flat/res.zip'], root / 'src/res')
    stage('resources', [aapt, root / 'src/res'], [work / 'flat/res.zip'],
          ['aapt2', 'compile', '--dir'], resource_compile, lambda: check_zip(work / 'flat/res.zip'))

    def core():
        run(['python3', root / 'tools/build-java-core.py', sdk, core_jdk, assets / 'java-core.jar'])
        (assets / 'java-core.stamp').write_text(hashlib.md5((assets / 'java-core.jar').read_bytes()).hexdigest()[:12] + '\n')
        run(['python3', root / 'tools/build-java-api.py', core_jdk, assets])
    stage('java-core', [sdk, core_jdk / 'jmods', core_jdk / 'release', root / 'tools/build-java-core.py', root / 'tools/build-java-api.py', core_jdk / 'lib/ct.sym', tool_paths[3]],
          [assets / 'java-core.jar', assets / 'java-core.stamp'] + [assets / f'java-api-{level}.{ext}' for level in (8, 11, 17) for ext in ('jar', 'stamp')], ['JDK21', 'core-release-api-v1'], core,
          lambda: check_zip(assets / 'java-core.jar'))
    stage('java-extras', lambda: [extras_jdk / 'jmods', extras_jdk / 'release',
          root / 'tools/build-java-se-extras.py', root / 'extras-compat', tool_paths[3]] + java_inputs + platform_runtime(),
          [libs[2]], ['JDK17', 'extras-portable-bridges-v1'],
          lambda: run(['python3', root / 'tools/build-java-se-extras.py', extras_jdk, libs[2]]),
          lambda: check_zip(libs[2]))

    def stubs():
        reset(work / 'stubs')
        run(java + ['-jar', libs[0], '-source', '1.8', '-target', '1.8', '-nowarn',
                    '-proceedOnError', '-d', work / 'stubs'] + sorted((root / 'tools/stubs').rglob('*.java')))
        check_classes(work / 'stubs')
        # Keep the original jar command and timestamps to preserve the device asset fingerprint.
        epoch = datetime.datetime(1980, 1, 1).timestamp()
        for path in (work / 'stubs').rglob('*'):
            os.utime(path, (epoch, epoch))
        run(['jar', 'cfM', 'java-stubs.jar', 'java'], work / 'stubs')
        shutil.copy2(work / 'stubs/java-stubs.jar', assets / 'java-stubs.jar')
        (assets / 'java-stubs.stamp').write_text(hashlib.md5((assets / 'java-stubs.jar').read_bytes()).hexdigest()[:12] + '\n')
    stage('java-stubs', java_inputs + [libs[0], root / 'tools/stubs'],
          [assets / 'java-stubs.jar', assets / 'java-stubs.stamp'], ['ECJ8', 'jar-cfM', '1980'], stubs,
          lambda: check_zip(assets / 'java-stubs.jar'))

    def link():
        reset(work / 'gen')
        run([aapt, 'link', '-I', sdk, '--manifest', root / 'src/AndroidManifest.xml', '-A', assets,
             '--java', work / 'gen', '-o', work / 'base.apk', work / 'flat/res.zip'])
        # Windows 的 aapt2 会把子目录资产写成 dir\\file，见上面那个函数。
        if os.name == 'nt':
            fix_windows_asset_names(work / 'base.apk')
    stage('link', [aapt, sdk, root / 'src/AndroidManifest.xml', assets, work / 'flat/res.zip'],
          [work / 'gen', work / 'base.apk'], ['aapt2', 'link', 'assets', 'R.java'], link,
          lambda: check_zip(work / 'base.apk'))

    def compile_app():
        reset(work / 'javasrc')
        reset(work / 'classes')
        shutil.copytree(root / 'src/java', work / 'javasrc', dirs_exist_ok=True)
        shutil.copytree(work / 'gen', work / 'javasrc', dirs_exist_ok=True)
        names = sorted(p.relative_to(work / 'javasrc').as_posix() for p in (work / 'javasrc').rglob('*.java'))
        # javac's argument-file quoting supports whitespace in filenames and paths.
        (work / 'list.txt').write_text('\n'.join(json.dumps(n, ensure_ascii=False) for n in names) + '\n')
        run(javac + ['-classpath', os.pathsep.join(str(p) for p in [sdk] + libs),
                     '-d', work / 'classes', '@' + str(work / 'list.txt')], work / 'javasrc')
    stage('javac', java_inputs + [root / 'src/java', work / 'gen', sdk] + libs,
          [work / 'classes'], ['javac', '--release', '8', 'UTF-8', 'all-sources'], compile_app,
          lambda: check_classes(work / 'classes'))
    print('class 数:', len(classes(work / 'classes')), flush=True)

    def compile_shim():
        reset(work / 'shim')
        reset(work / 'shimstubs')
        run(javac + ['-d', work / 'shimstubs'] + sorted((root / 'shim/stubs').rglob('*.java')))
        run(javac + ['-d', work / 'shim', '-classpath', str(work / 'shimstubs') + os.pathsep + str(work / 'classes')]
            + sorted((root / 'shim/java').rglob('*.java')))
        check_classes(work / 'shim')
        with zipfile.ZipFile(work / 'shim-classpath.jar', 'w') as archive:
            for path in classes(work / 'shim'):
                add_zip(archive, path.relative_to(work / 'shim').as_posix(), path.read_bytes())
    stage('shim', java_inputs + [root / 'shim', work / 'classes'],
          [work / 'shim', work / 'shim-classpath.jar'], ['javac', '--release', '8', 'UTF-8', 'all-shim'],
          compile_shim, lambda: check_zip(work / 'shim-classpath.jar'))
    print('shim 类:', len(classes(work / 'shim')), flush=True)

    def desugar_runtime():
        reset(work / 'desugar-dex')
        run(java + ['-cp', libs[1], 'com.android.tools.r8.L8', '--release', '--lib', sdk,
                    '--min-api', '21', '--desugared-lib', desugar_config,
                    '--output', work / 'desugar-dex'] + desugar_libs)
    stage('desugar-runtime', java_inputs + [sdk, libs[1], desugar_config] + desugar_libs,
          [work / 'desugar-dex'], ['L8', 'release', 'min21', 'desugar-jdk-libs-2.0.4'],
          desugar_runtime, lambda: check_dex(work / 'desugar-dex'))

    # Keep desugaring inside the Eclipse compiler/formatter dependency boundary.
    # java-se-extras and shim expose standard Java APIs to separately compiled
    # user programs; rewriting their public Optional/time signatures would break
    # those callers. JDT's app boundary uses only ordinary strings/collections.
    compiler_libs = [libs[0]] + jdt_libs
    application_libs = libs[1:3] + git_libs

    def jdt_dex():
        reset(work / 'jdt-dex')
        run(java + ['-cp', libs[1], 'com.android.tools.r8.D8', '--release', '--lib', sdk,
                    '--classpath', libs[2], '--min-api', '21', '--desugared-lib', desugar_config,
                    '--output', work / 'jdt-dex'] + compiler_libs)
        check_dex(work / 'jdt-dex')
    stage('jdt-dex', java_inputs + [sdk, libs[1], libs[2], desugar_config] + compiler_libs,
          [work / 'jdt-dex'], ['D8', 'release', 'min21', 'isolated-ecj-jdt-core-library-desugar'],
          jdt_dex, lambda: check_dex(work / 'jdt-dex'))

    def program_class_inputs():
        """D8 的程序类输入。

        Linux 上一个个文件传就行。Windows 一条命令大概只给 32k 字符，这里 1578 个
        class 的路径塞不下（报 WinError 206），所以在 Windows 上打成临时 jar 再传，
        类的集合和顺序不变。
        """
        files = classes(work / 'classes') + classes(work / 'shim')
        if os.name != 'nt':
            return files
        archive = work / 'program-input.jar'
        archive.unlink(missing_ok=True)
        with zipfile.ZipFile(archive, 'w') as output:
            for path in files:
                add_zip(output, path.relative_to(work).as_posix(), path.read_bytes())
        return [archive]

    def dex():
        reset(work / 'dex-program')
        classpath = [arg for library in compiler_libs for arg in ('--classpath', library)]
        run(java + ['-cp', libs[1], 'com.android.tools.r8.D8', '--release', '--lib', sdk,
                    '--min-api', '21', '--output', work / 'dex-program'] + classpath
            + program_class_inputs() + application_libs)
        check_dex(work / 'dex-program')
        reset(work / 'dex')
        run(java + ['-cp', libs[1], 'com.android.tools.r8.D8', '--release', '--lib', sdk,
                    '--min-api', '21', '--no-desugaring', '--output', work / 'dex']
            + sorted((work / 'dex-program').glob('classes*.dex'))
            + sorted((work / 'jdt-dex').glob('classes*.dex')))
        # L8 emits a separate desugared library. D8 deliberately rejects mixing
        # its j$. namespace with ordinary code; keep those DEX files separate in
        # the APK, as additional multidex entries, without re-desugaring them.
        check_dex(work / 'dex')
        check_dex(work / 'desugar-dex')
        next_index = len(list((work / 'dex').glob('classes*.dex'))) + 1
        for library_dex in sorted((work / 'desugar-dex').glob('classes*.dex'),
                                  key=lambda path: (len(path.name), path.name)):
            shutil.copyfile(library_dex, work / 'dex' / ('classes' + str(next_index) + '.dex'))
            next_index += 1
        check_dex(work / 'dex')
    stage('dex', java_inputs + [sdk, work / 'classes', work / 'shim', desugar_config,
                               work / 'jdt-dex', work / 'desugar-dex'] + libs,
          [work / 'dex'], ['D8', 'release', 'min21', 'isolated-jdt-desugar-merge-app-append-l8',
                          'all-program-classes-and-libraries'], dex, lambda: check_dex(work / 'dex'))

    def package():
        shutil.copy2(work / 'base.apk', work / 'unsigned.apk')
        with zipfile.ZipFile(work / 'unsigned.apk', 'a') as archive:
            for path in sorted((work / 'dex').glob('classes*.dex')):
                add_zip(archive, path.name, path.read_bytes())
            for library in [libs[0], libs[2]] + git_libs:
                with zipfile.ZipFile(library) as resources:
                    for name in sorted(resources.namelist()):
                        if library in git_libs and name == 'about.html':
                            add_zip(archive, 'assets/git-licenses/' + library.stem + '-about.html',
                                    resources.read(name))
                        elif library in git_libs and name.startswith('META-INF/services/') and not name.endswith('/'):
                            add_zip(archive, name, resources.read(name))
                        elif library in git_libs and name.startswith('META-INF/') and any(
                                token in name.upper() for token in ('LICENSE', 'NOTICE', 'COPYING')):
                            add_zip(archive, 'assets/git-licenses/' + library.stem + '-' + name.rsplit('/', 1)[-1],
                                    resources.read(name))
                        elif not name.endswith(('.class', '/')) and not name.startswith('META-INF/'):
                            add_zip(archive, name, resources.read(name))
            for notice in sorted((root / 'libs/git').glob('*.txt')):
                add_zip(archive, 'assets/git-licenses/' + notice.name, notice.read_bytes())
            add_jdt_resources(archive, jdt_libs)
            for notice in sorted((root / 'libs/jdt').glob('*.txt')):
                add_zip(archive, 'assets/jdt-licenses/' + notice.name, notice.read_bytes())
            for notice in sorted(desugar_dir.rglob('*.txt')):
                add_zip(archive, 'assets/desugar-licenses/' + notice.relative_to(desugar_dir).as_posix(),
                        notice.read_bytes())
    stage('package', [work / 'base.apk', work / 'dex', libs[0], libs[2], root / 'libs/git',
                      root / 'libs/jdt', desugar_dir], [work / 'unsigned.apk'],
          ['all-dex', 'ECJ-extras-Git-JDT-desugar-resources-and-notices', 'ZIP_DEFLATED', '1980'], package,
          lambda: check_zip(work / 'unsigned.apk'))

    signed = work / 'jide-signed.apk'
    idsig = work / 'jide-signed.apk.idsig'
    def sign():
        signed.unlink(missing_ok=True)
        idsig.unlink(missing_ok=True)
        run(java + ['-jar', args.signer, 'sign', '--key', args.key, '--cert', args.cert,
                    '--v4-signing-enabled', 'true', '--out', signed, work / 'unsigned.apk'])
        run(java + ['-jar', args.signer, 'verify', '--verbose', '--v4-signature-file', idsig, signed])
    stage('sign', java_inputs + [Path(args.signer), Path(args.key), Path(args.cert), work / 'unsigned.apk'],
          [signed, idsig], ['apksigner', 'v4=true', 'verify-explicit-idsig'], sign,
          lambda: check_zip(signed))
    if stable_inputs != snapshot(sources + user_assets() + platform_runtime()):
        raise RuntimeError('Build inputs changed during build; existing dist APK was preserved')
    dist = root / 'dist'
    dist.mkdir(exist_ok=True)
    publish_pair(((signed, dist / 'jide.apk'), (idsig, dist / 'jide.apk.idsig')))
    cache.finish()
    print('DONE ' + str(dist / 'jide.apk'), flush=True)


if __name__ == '__main__':
    try:
        main()
    except subprocess.CalledProcessError as error:
        sys.exit(error.returncode)
    except (OSError, ValueError, RuntimeError) as error:
        print('构建失败:', str(error), file=sys.stderr)
        sys.exit(1)
