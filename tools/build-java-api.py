# !/usr/bin/env python3
"""Build release-specific Java SE signatures from the installed JDK ct.sym."""
import hashlib
import pathlib
import sys
import zipfile

jdk, assets = map(pathlib.Path, sys.argv[1:])
with zipfile.ZipFile(jdk / 'lib/ct.sym') as source:
    for release in (8, 11, 17):
        code = '0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ'[release]
        entries = {}
        for name in source.namelist():
            parts = name.split('/', 2)
            if len(parts) != 3 or code not in parts[0] or not name.endswith('.sig'):
                continue
            path = parts[2][:-4] + '.class'
            if path == 'module-info.class':
                continue
            data = source.read(name)
            if path in entries and entries[path] != data:
                raise RuntimeError('Conflicting release signature: ' + path)
            entries[path] = data
        if 'java/lang/Object.class' not in entries:
            raise RuntimeError('Missing release signatures: ' + str(release))
        target = assets / ('java-api-' + str(release) + '.jar')
        with zipfile.ZipFile(target, 'w', zipfile.ZIP_DEFLATED) as output:
            for name, data in sorted(entries.items()):
                info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
                info.compress_type = zipfile.ZIP_DEFLATED
                output.writestr(info, data)
        target.with_suffix('.stamp').write_text(hashlib.sha256(target.read_bytes()).hexdigest()[:16] + '\n')
        print('Java API', release, len(entries), 'types')
