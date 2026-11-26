# !/usr/bin/env python3
"""JIDE 构建入口。

    python build.py            增量构建
    python build.py --clean    清掉 .build 重新来

这里只管找 JDK、Android SDK、aapt2 和 apksigner，找完把参数丢给 tools/build-apk.py。
JDK 21 出 java-core.jar 和 java-api-*.jar，JDK 17 出 java-se-extras.jar，两个都要带 jmods。

Build entry point. It only locates the JDK, the Android SDK, aapt2 and apksigner, then
hands the arguments to tools/build-apk.py. JDK 21 produces java-core.jar and
java-api-*.jar, JDK 17 produces java-se-extras.jar; both need jmods.
"""
import argparse
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent
MIN_JDK = 17

# 控制台和日志都按 UTF-8 走，省得中文变乱码
for stream in (sys.stdout, sys.stderr):
    try:
        stream.reconfigure(encoding='utf-8', errors='replace')
    except (AttributeError, ValueError):
        pass


def fail(message):
    print('构建预检失败: ' + message, file=sys.stderr)
    sys.exit(2)


def jdk_version(path):
    """读 release 里的 JAVA_VERSION，读不到就看目录名。"""
    release = Path(path) / 'release'
    try:
        for line in release.read_text(encoding='utf-8', errors='replace').splitlines():
            if line.startswith('JAVA_VERSION='):
                value = line.split('=', 1)[1].strip().strip('"\'')
                match = re.match(r'(?:1\.)?(\d+)', value)
                if match:
                    return int(match.group(1))
    except OSError:
        pass
    match = re.search(r'(?:1\.)?(\d+)', Path(path).name)
    return int(match.group(1)) if match else 0


def is_jdk(path, version):
    path = Path(path)
    if not (path / 'bin' / ('javac.exe' if os.name == 'nt' else 'javac')).is_file():
        return False
    if not any((path / 'jmods').glob('*.jmod')):
        return False
    return jdk_version(path) == version


def jdk_candidates():
    home = Path.home()
    bases = [home / '.jdks', Path('D:/.jdks'), Path('C:/Program Files/Java'),
             Path('C:/Program Files/Eclipse Adoptium'), Path('C:/Program Files/Amazon Corretto'),
             Path('C:/Program Files/Microsoft'), Path('/usr/lib/jvm'), Path('/opt'),
             home / '.sdkman/candidates/java']
    prefix = os.environ.get('PREFIX')            # Termux
    if prefix:
        bases.append(Path(prefix) / 'lib/jvm')
    for base in bases:
        if not base.is_dir():
            continue
        for entry in sorted(base.iterdir()):
            if entry.is_dir():
                yield entry


def find_jdk(explicit, version, flag):
    if explicit:
        if is_jdk(explicit, version):
            return Path(explicit).resolve()
        fail('%s 指向的 JDK %d 不可用（需要 bin/javac 与 jmods/*.jmod）: %s' % (flag, version, explicit))
    for candidate in jdk_candidates():
        if is_jdk(candidate, version):
            return candidate.resolve()
    fail('没找到带 jmods 的 JDK %d，装好之后用 %s 指过去' % (version, flag))


def find_sdk(explicit):
    if explicit:
        return Path(explicit).resolve()
    for name in ('ANDROID_HOME', 'ANDROID_SDK_ROOT'):
        value = os.environ.get(name)
        if value and Path(value).is_dir():
            return Path(value).resolve()
    for candidate in (Path(os.environ.get('LOCALAPPDATA') or '') / 'Android' / 'Sdk',
                      Path.home() / 'Android' / 'Sdk', Path.home() / 'Library/Android/sdk',
                      Path('/usr/lib/android-sdk'), Path('/opt/android-sdk')):
        if (candidate / 'build-tools').is_dir():
            return candidate.resolve()
    local = ROOT / 'local.properties'
    if local.is_file():
        for line in local.read_text(encoding='utf-8', errors='replace').splitlines():
            if line.startswith('sdk.dir='):
                value = line[len('sdk.dir='):].replace('\\\\', '\\').replace('\\:', ':').rstrip('\\')
                if Path(value).is_dir():
                    return Path(value).resolve()
    fail('没找到 Android SDK，设一个 ANDROID_HOME，或者在 local.properties 里写 sdk.dir')


def tool_version(directory):
    return tuple(int(part) for part in re.findall(r'\d+', directory.name)) or (0,)


def find_toolchain(sdk, aapt2, signer):
    if aapt2 and signer:
        return Path(aapt2).resolve(), Path(signer).resolve()
    build_tools = sdk / 'build-tools'
    choices = [entry for entry in sorted(build_tools.iterdir(), key=tool_version, reverse=True)
               if (entry / 'aapt2.exe').is_file() or (entry / 'aapt2').is_file()]
    choices = [entry for entry in choices if (entry / 'lib' / 'apksigner.jar').is_file()]
    if not choices:
        fail('SDK 的 build-tools 里找不到 aapt2 与 lib/apksigner.jar: %s' % build_tools)
    picked = choices[0]
    aapt2 = aapt2 or str(picked / ('aapt2.exe' if os.name == 'nt' else 'aapt2'))
    signer = signer or str(picked / 'lib' / 'apksigner.jar')
    return Path(aapt2).resolve(), Path(signer).resolve()


def find_openssl():
    found = shutil.which('openssl')
    if found:
        return found
    for candidate in (r'C:/Program Files/Git/usr/bin/openssl.exe', '/usr/bin/openssl', '/usr/local/bin/openssl'):
        if Path(candidate).is_file():
            return candidate
    return None


def signing_inputs():
    """返回私钥和证书。没有就现生成一对自签名的，放在 signing/ 下复用。"""
    key = ROOT / 'testkey.pk8'
    cert = ROOT / 'testkey.x509.pem'
    if key.is_file() and cert.is_file():
        return key, cert
    directory = ROOT / 'signing'
    key = directory / 'jide.pk8'
    cert = directory / 'jide.x509.pem'
    if key.is_file() and cert.is_file():
        return key, cert
    openssl = find_openssl()
    if not openssl:
        fail('没有签名钥匙。把 testkey.pk8 和 testkey.x509.pem 放进来，或者装一个 openssl 让我生成')
    directory.mkdir(parents=True, exist_ok=True)
    pem = directory / 'jide-key.pem'
    print('没有签名钥匙，先生成一对: %s' % directory)
    subprocess.run([openssl, 'genrsa', '-out', str(pem), '2048'], check=True, capture_output=True)
    subprocess.run([openssl, 'pkcs8', '-topk8', '-inform', 'PEM', '-outform', 'DER', '-nocrypt',
                    '-in', str(pem), '-out', str(key)], check=True, capture_output=True)
    subprocess.run([openssl, 'req', '-new', '-x509', '-days', '10950', '-key', str(pem),
                    '-out', str(cert), '-subj', '/CN=JIDE'], check=True, capture_output=True)
    return key, cert

def ensure_python3():
    """流水线里用 python3 这个名字调子进程，没有就补个别名。"""
    directory = Path(sys.executable).parent
    alias = directory / ('python3.exe' if os.name == 'nt' else 'python3')
    if alias.exists():
        return directory
    try:
        if os.name == 'nt':
            subprocess.run(['cmd', '/c', 'mklink', '/H', str(alias), str(sys.executable)],
                           check=True, capture_output=True)
        else:
            os.link(sys.executable, alias)
    except (OSError, subprocess.CalledProcessError):
        if not alias.exists():
            fail('补不上 python3 别名，去 %s 把 %s 复制成 python3 也行'
                 % (directory, Path(sys.executable).name))
    return directory


def main():
    parser = argparse.ArgumentParser(description='JIDE 构建入口（aapt2 -> javac -> d8/L8 -> jar -> apksigner）')
    parser.add_argument('--clean', action='store_true', help='清掉 .build 后全量构建')
    parser.add_argument('--java-core-jdk', default=os.environ.get('JIDE_JAVA_CORE_JDK'),
                        help='JDK 21（带 jmods），生成 java-core.jar / java-api-*.jar')
    parser.add_argument('--java-extras-jdk', default=os.environ.get('JIDE_JAVA_EXTRAS_JDK'),
                        help='JDK 17（带 jmods），生成 java-se-extras.jar')
    parser.add_argument('--sdk', default=None, help='Android SDK 目录')
    parser.add_argument('--aapt2', default=os.environ.get('JIDE_AAPT2'), help='aapt2 可执行文件')
    parser.add_argument('--apksigner', default=os.environ.get('JIDE_APKSIGNER_JAR'), help='apksigner.jar')
    args = parser.parse_args()

    if sys.version_info < (3, 8):
        fail('需要 Python 3.8 或更新版本')

    core_jdk = find_jdk(args.java_core_jdk, 21, '--java-core-jdk')
    extras_jdk = find_jdk(args.java_extras_jdk, 17, '--java-extras-jdk')
    sdk = find_sdk(args.sdk)
    aapt2, signer = find_toolchain(sdk, args.aapt2, args.apksigner)

    android_jar = ROOT / 'android.jar'
    if not android_jar.is_file():
        platforms = [entry for entry in sorted((sdk / 'platforms').iterdir(), reverse=True)
                     if (entry / 'android.jar').is_file()] if (sdk / 'platforms').is_dir() else []
        if not platforms:
            fail('仓库根目录没有 android.jar，SDK 里也没翻到 platforms/*/android.jar')
        android_jar = platforms[0] / 'android.jar'

    key, cert = signing_inputs()

    print('环境:')
    print('SDK = %s' % android_jar)
    print('aapt2 = %s' % aapt2)
    print('apksigner = %s' % signer)
    print('java-core JDK = %s' % core_jdk)
    print('java-se-extras JDK = %s' % extras_jdk)

    python_dir = ensure_python3()
    environment = dict(os.environ)
    java_bin = core_jdk / 'bin'
    environment['JAVA_HOME'] = str(core_jdk)
    environment['PATH'] = os.pathsep.join([str(java_bin), str(python_dir), environment.get('PATH', '')])
    environment['PYTHONDONTWRITEBYTECODE'] = '1'
    environment['PYTHONIOENCODING'] = 'utf-8'
    temporary = ROOT / '.build' / 'tmp'
    temporary.mkdir(parents=True, exist_ok=True)
    environment['TMPDIR'] = str(temporary)
    environment['JAVA_TOOL_OPTIONS'] = '-Djava.io.tmpdir=%s -XX:-UsePerfData' % temporary
    if os.name == 'nt':
        # Windows 没有 fcntl：用 tools/windows/fcntl.py 的 msvcrt 实现（POSIX 上用真 fcntl）。
        environment['PYTHONPATH'] = str(ROOT / 'tools' / 'windows')

    command = [sys.executable, '-B', str(ROOT / 'tools' / 'build-apk.py'),
               '--project', str(ROOT),
               '--android', str(android_jar),
               '--aapt2', str(aapt2),
               '--signer', str(signer),
               '--key', str(key),
               '--cert', str(cert),
               '--core-jdk', str(core_jdk),
               '--extras-jdk', str(extras_jdk)]
    if args.clean:
        command.append('--clean')

    result = subprocess.run(command, cwd=str(ROOT), env=environment)
    if result.returncode != 0:
        sys.exit(result.returncode)

    apk = ROOT / 'dist' / 'jide.apk'
    if not apk.is_file():
        fail('构建结束但没有产物: %s' % apk)
    print('产物: %s (%.1f MB)' % (apk, apk.stat().st_size / (1024 * 1024)))
    return 0


if __name__ == '__main__':
    sys.exit(main())
