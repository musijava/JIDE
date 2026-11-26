# !/usr/bin/env python3
"""Adapt Eclipse caller-identification and spin hints unsupported by Android.

Parser, DOM and formatter classes are kept intact. Standard Java library APIs
are handled by D8 plus the official desugar_jdk_libs configuration instead.
Run after verifying upstream JAR hashes; --check is read-only and offline.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import struct
import subprocess
import tempfile
import zipfile


COMPAT_JAR = 'jide-jdt-android-compat.jar'
STACK_WALKER = b'com/jide/jdtcompat/StackWalker'
RUNTIME_COMPAT = b'com/jide/jdtcompat/RuntimeCompat'
SOURCES = {
    'StackWalker.java': r'''package com.jide.jdtcompat;

/** Caller-class lookup used by Eclipse logging; does not inspect parser state. */
public final class StackWalker {
    public enum Option { RETAIN_CLASS_REFERENCE, SHOW_REFLECT_FRAMES, SHOW_HIDDEN_FRAMES }
    private StackWalker() { }
    public static StackWalker getInstance() { return new StackWalker(); }
    public static StackWalker getInstance(Option option) {
        if (option == null) throw new NullPointerException("option");
        return new StackWalker();
    }
    public Class<?> getCallerClass() {
        int visible = 0;
        for (StackTraceElement frame : new Throwable().getStackTrace()) {
            String name = frame.getClassName();
            if (name.equals(StackWalker.class.getName())
                    || name.startsWith("java.lang.reflect.")
                    || name.startsWith("sun.reflect.")
                    || name.startsWith("jdk.internal.reflect.")
                    || name.startsWith("java.lang.invoke.")) continue;
            // getCallerClass returns the caller of the method invoking it.
            if (visible++ == 0) continue;
            ClassLoader loader = Thread.currentThread().getContextClassLoader();
            try {
                return Class.forName(name, false, loader);
            } catch (ClassNotFoundException ignored) {
                try {
                    return Class.forName(name, false, StackWalker.class.getClassLoader());
                } catch (ClassNotFoundException unavailable) {
                    return Object.class;
                }
            }
        }
        return Object.class;
    }
}
''',
    'RuntimeCompat.java': r'''package com.jide.jdtcompat;

/** onSpinWait is an optional processor performance hint and may be a no-op. */
public final class RuntimeCompat {
    private RuntimeCompat() { }
    public static void onSpinWait() { }
}
''',
}


def pool(data):
    count = struct.unpack_from('>H', data, 8)[0]
    entries, offset, index = [None], 10, 1
    while index < count:
        tag = data[offset]
        offset += 1
        if tag == 1:
            size = 2 + struct.unpack_from('>H', data, offset)[0]
        elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
            size = 4
        elif tag in (5, 6):
            size = 8
        elif tag in (7, 8, 16, 19, 20):
            size = 2
        elif tag == 15:
            size = 3
        else:
            raise ValueError('Unknown constant-pool tag: ' + str(tag))
        entries.append((tag, data[offset:offset + size]))
        offset += size
        if tag in (5, 6):
            entries.append(None)
            index += 1
        index += 1
    return entries, data[offset:]


def adapt_class(data):
    entries, remainder = pool(data)
    changes = set()
    for index, entry in enumerate(entries):
        if entry is not None and entry[0] == 1:
            original = entry[1][2:]
            changed = original.replace(b'java/lang/StackWalker', STACK_WALKER)
            if original != changed:
                entries[index] = (1, struct.pack('>H', len(changed)) + changed)
                changes.add('StackWalker caller-identification bridge')

    def utf8(index):
        return entries[index][1][2:]

    for index, entry in list(enumerate(entries)):
        if entry is None or entry[0] not in (10, 11):
            continue
        owner, name_type = struct.unpack('>HH', entry[1])
        class_name = utf8(struct.unpack('>H', entries[owner][1])[0])
        name, descriptor = struct.unpack('>HH', entries[name_type][1])
        if class_name == b'java/lang/Thread' and utf8(name) == b'onSpinWait' \
                and utf8(descriptor) == b'()V':
            utf8_index = len(entries)
            entries.append((1, struct.pack('>H', len(RUNTIME_COMPAT)) + RUNTIME_COMPAT))
            class_index = len(entries)
            entries.append((7, struct.pack('>H', utf8_index)))
            entries[index] = (entry[0], struct.pack('>HH', class_index, name_type))
            changes.add('Thread.onSpinWait optional hint bridge')
    if not changes:
        return data, []
    result = bytearray(data[:8] + struct.pack('>H', len(entries)))
    for entry in entries[1:]:
        if entry is not None:
            result.append(entry[0])
            result.extend(entry[1])
    result.extend(remainder)
    return bytes(result), sorted(changes)


def jar_bytes(entries):
    import io
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, 'w', zipfile.ZIP_DEFLATED) as archive:
        for name, data in sorted(entries.items()):
            item = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            item.compress_type = zipfile.ZIP_DEFLATED
            item.external_attr = 0o644 << 16
            archive.writestr(item, data)
    return buffer.getvalue()


def replace_bytes(path, data):
    if path.exists() and path.read_bytes() == data:
        return
    temporary = path.with_name(path.name + '.pending')
    temporary.write_bytes(data)
    os.replace(temporary, path)


def build_bridge(directory, temporary):
    with tempfile.TemporaryDirectory(prefix='jdt-android-adapter-', dir=temporary) as work:
        work = Path(work)
        sources, classes = work / 'sources', work / 'classes'
        sources.mkdir()
        classes.mkdir()
        for name, source in SOURCES.items():
            (sources / name).write_text(source, encoding='utf8')
        subprocess.run(['javac', '-J-XX:-UsePerfData', '-J-Djava.io.tmpdir=' + str(temporary),
                        '--release', '8', '-g:none', '-encoding', 'UTF-8', '-d', str(classes)]
                       + [str(sources / name) for name in sorted(SOURCES)], check=True)
        return jar_bytes({p.relative_to(classes).as_posix(): p.read_bytes()
                          for p in classes.rglob('*.class')})


def adapt_directory(directory, check=False):
    directory = Path(directory).resolve()
    libraries = sorted(p for p in directory.glob('*.jar') if p.name != COMPAT_JAR)
    if not libraries:
        raise RuntimeError('No upstream JDT runtime JARs in ' + str(directory))
    report = []
    for library in libraries:
        before = library.read_bytes()
        entries, changes = {}, {}
        with zipfile.ZipFile(library) as archive:
            for name in archive.namelist():
                data = archive.read(name)
                if name.endswith('.class'):
                    data, kinds = adapt_class(data)
                    if kinds:
                        changes[name] = kinds
                entries[name] = data
        if check and changes:
            raise RuntimeError('Unadapted Android API references: ' + str(library) + ': ' + str(changes))
        if changes:
            # Original Eclipse signatures no longer describe modified JAR bytes.
            entries = {name: data for name, data in entries.items() if not (
                name.startswith('META-INF/') and name.upper().endswith(('.SF', '.RSA', '.DSA', '.EC')))}
            replace_bytes(library, jar_bytes(entries))
        report.append({'file': library.name, 'before_sha256': hashlib.sha256(before).hexdigest(),
                       'packaged_sha256': hashlib.sha256(library.read_bytes()).hexdigest(),
                       'adaptations': changes})
    target = directory / COMPAT_JAR
    if check:
        if not target.is_file():
            raise RuntimeError('Missing Android caller-identification bridge: ' + str(target))
        with zipfile.ZipFile(target) as archive:
            for name in ('StackWalker.class', 'StackWalker$Option.class', 'RuntimeCompat.class'):
                data = archive.read('com/jide/jdtcompat/' + name)
                if struct.unpack_from('>H', data, 6)[0] != 52:
                    raise RuntimeError('Bridge must use Java 8 bytecode: ' + name)
    else:
        temporary = Path(os.environ.get('TMPDIR', str(directory / '.adapter-tmp'))).resolve()
        temporary.mkdir(parents=True, exist_ok=True)
        replace_bytes(target, build_bridge(directory, temporary))
    report.append({'file': target.name, 'packaged_sha256': hashlib.sha256(target.read_bytes()).hexdigest(),
                   'adaptations': ['Java 8 caller-identification and optional spin-wait hint bridge']})
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--directory', type=Path, default=Path(__file__).resolve().parent)
    parser.add_argument('--check', action='store_true')
    args = parser.parse_args()
    print(json.dumps(adapt_directory(args.directory, args.check), ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
