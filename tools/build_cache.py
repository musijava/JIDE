"""分阶段缓存：每次都先比内容指纹，缓存记录只当线索。"""
import hashlib
import fcntl
import json
import os
from pathlib import Path
import shutil
import time


def acquire_lock(path):
    stream = Path(path).open('a')
    try:
        fcntl.flock(stream.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        stream.close()
        raise RuntimeError('已有 JIDE 构建正在运行，请等待它完成后再构建')
    return stream


def publish_pair(pairs):
    """Prepare both files before replacing either; restore the old pair on publish failure."""
    pending, backups, replaced = {}, {}, []
    rollback_failed = False
    try:
        for source, destination in pairs:
            source, destination = Path(source), Path(destination)
            if not destination.is_file() or sha256(source) != sha256(destination):
                path = destination.with_name(destination.name + '.pending')
                pending[destination] = path
                shutil.copy2(source, path)
                if sha256(source) != sha256(path):
                    raise RuntimeError('Published file copy failed verification: ' + str(path))
        for destination in pending:
            backup = destination.with_name(destination.name + '.rollback')
            backup.unlink(missing_ok=True)
            if destination.exists():
                try:
                    os.link(destination, backup)
                except OSError:
                    shutil.copy2(destination, backup)
                backups[destination] = backup
            else:
                backups[destination] = None
        for destination, path in pending.items():
            os.replace(path, destination)
            replaced.append(destination)
    except Exception:
        try:
            for destination in reversed(replaced):
                backup = backups[destination]
                if backup is None:
                    destination.unlink(missing_ok=True)
                else:
                    os.replace(backup, destination)
        except Exception as error:
            rollback_failed = True
            raise RuntimeError('APK pair rollback failed; recovery files: '
                               + ', '.join(str(p) for p in backups.values() if p is not None)
                               + '; ' + str(error)) from error
        raise
    finally:
        for path in pending.values():
            path.unlink(missing_ok=True)
        # A failed rollback leaves backups for recovery rather than deleting the old APK.
        if not rollback_failed:
            for backup in backups.values():
                if backup is not None:
                    backup.unlink(missing_ok=True)


def sha256(path):
    digest = hashlib.sha256()
    with Path(path).open('rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''):
            digest.update(block)
    return digest.hexdigest()


def snapshot(paths, required=True):
    result = {}
    for item in paths:
        path = Path(item)
        if path.is_file():
            result[str(path)] = {'kind': 'file', 'sha256': sha256(path)}
        elif path.is_dir():
            files = {p.relative_to(path).as_posix(): sha256(p)
                     for p in sorted(path.rglob('*')) if p.is_file()}
            result[str(path)] = {'kind': 'directory', 'files': files}
        elif required:
            raise FileNotFoundError('Missing build input/output: ' + str(path))
        else:
            return None
    return result


def write_json(path, value):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_name(path.name + '.tmp')
    temporary.write_text(json.dumps(value, sort_keys=True, indent=2) + '\n', encoding='utf8')
    os.replace(temporary, path)


class StageCache:
    def __init__(self, directory, report, identity):
        self.directory = Path(directory)
        self.directory.mkdir(parents=True, exist_ok=True)
        self.report_path = Path(report)
        self.identity = identity
        self.started = time.monotonic()
        self.report = {'started_at_unix': time.time(), 'stages': [], 'completed': False}

    def run(self, name, inputs, outputs, recipe, action, validate=None):
        started = time.monotonic()
        before = snapshot(inputs() if callable(inputs) else inputs)
        key = hashlib.sha256(json.dumps({'identity': self.identity, 'recipe': recipe,
                                         'inputs': before}, sort_keys=True).encode()).hexdigest()
        state = self.directory / (name + '.json')
        cached = None
        try:
            cached = json.loads(state.read_text(encoding='utf8'))
        except (OSError, ValueError):
            pass
        hit = isinstance(cached, dict) and cached.get('key') == key \
            and isinstance(cached.get('outputs'), dict) \
            and cached.get('outputs') == snapshot(outputs, required=False)
        entry = {'stage': name, 'cache_hit': hit, 'key': key}
        self.report['stages'].append(entry)
        write_json(self.report_path, self.report)
        print(name + ': ' + ('cache hit' if hit else 'rebuild'), flush=True)
        try:
            if not hit:
                state.unlink(missing_ok=True)
                action()
                if validate:
                    validate()
                after = snapshot(inputs() if callable(inputs) else inputs)
                if before != after:
                    raise RuntimeError('Build inputs changed during ' + name + '; rerun with stable inputs')
                produced = snapshot(outputs)
                write_json(state, {'key': key, 'outputs': produced})
            entry['completed'] = True
        except Exception as error:
            entry['error'] = str(error)
            raise
        finally:
            entry['seconds'] = time.monotonic() - started
            print(name + ': %.3fs' % entry['seconds'], flush=True)
            write_json(self.report_path, self.report)
        return hit

    def finish(self):
        self.report['completed'] = True
        self.report['seconds'] = time.monotonic() - self.started
        write_json(self.report_path, self.report)
        print('构建阶段合计: %.3fs' % self.report['seconds'], flush=True)
