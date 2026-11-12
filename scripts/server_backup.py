"""Local scheduled snapshots and opt-in retention, using the shipped JVM main.

The backup directory and distribution must be operator-controlled local paths.
This is not encryption, ACL validation, secret backup or a service scheduler.
"""
import argparse
from contextlib import closing, contextmanager
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import sqlite3
import subprocess
import tempfile
import uuid

PATTERN = re.compile(r'xallor-([a-f0-9]{32})\.json')
MARKER = '.xallor-backup-set.json'


def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def local_directory(path):
    path = Path(os.path.abspath(path))
    if not path.is_dir() or path.is_symlink() or path.resolve() != path:
        raise ValueError('Expected an existing directory without linked ancestors')
    return path


def regular(path):
    if path.is_symlink() or not path.is_file() or path.resolve().parent != path.parent:
        raise ValueError('Expected a regular file in the managed directory')
    return path


def publish_json(path, value):
    descriptor, name = tempfile.mkstemp(prefix='.pending-', dir=path.parent)
    temporary = Path(name)
    try:
        with os.fdopen(descriptor, 'w', encoding='utf-8') as stream:
            json.dump(value, stream, ensure_ascii=False, indent=2)
            stream.write('\n'); stream.flush(); os.fsync(stream.fileno())
        # Atomic, exclusive publication. No overwrite on either POSIX or Windows.
        os.link(temporary, path)
    finally:
        temporary.unlink(missing_ok=True)


def source_id(database):
    return hashlib.sha256(os.path.normcase(str(database.resolve())).encode('utf-8')).hexdigest()


def initialize(directory, database):
    directory = local_directory(directory)
    regular(database.resolve())
    if any(directory.iterdir()):
        raise ValueError('Initialize only an empty operator-protected directory')
    marker = dict(format=1, setId=uuid.uuid4().hex, sourceId=source_id(database))
    publish_json(directory/MARKER, marker)
    return marker


def read_marker(directory):
    value = json.loads(regular(directory/MARKER).read_text(encoding='utf-8'))
    if type(value.get('format')) is not int or value['format'] != 1 or not re.fullmatch('[a-f0-9]{32}', value.get('setId', '')) or not re.fullmatch('[a-f0-9]{64}', value.get('sourceId', '')):
        raise ValueError('Unsupported backup-set marker')
    return value


@contextmanager
def locked(directory):
    path = directory/'.backup.lock'
    if path.exists() or path.is_symlink(): regular(path)
    with path.open('a+b') as stream:
        stream.seek(0, 2)
        if stream.tell() == 0: stream.write(b'0'); stream.flush()
        stream.seek(0)
        if os.name == 'nt':
            import msvcrt
            msvcrt.locking(stream.fileno(), msvcrt.LK_NBLCK, 1)
        else:
            import fcntl
            fcntl.flock(stream.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        try: yield
        finally:
            stream.seek(0)
            if os.name == 'nt': msvcrt.locking(stream.fileno(), msvcrt.LK_UNLCK, 1)
            else: fcntl.flock(stream.fileno(), fcntl.LOCK_UN)


def inspect_database(path):
    regular(path)
    with closing(sqlite3.connect(path.as_uri()+'?mode=ro', uri=True)) as db:
        if db.execute('PRAGMA quick_check').fetchall() != [('ok',)] or db.execute('PRAGMA foreign_key_check').fetchall():
            raise ValueError('Snapshot database integrity failed')
        version = db.execute('PRAGMA user_version').fetchone()[0]
        if version not in (1, 2): raise ValueError('Unsupported snapshot schema')
        return version


def inventory(directory, marker):
    records = []
    for manifest in sorted(directory.glob('xallor-*.json')):
        match = PATTERN.fullmatch(manifest.name)
        if not match: raise ValueError('Unexpected manifest name in backup set')
        value = json.loads(regular(manifest).read_text(encoding='utf-8'))
        database = directory/(manifest.stem+'.db')
        if type(value.get('format')) is not int or value['format'] != 1 or value.get('setId') != marker['setId'] or value.get('id') != match[1]:
            raise ValueError('Foreign or unsupported backup manifest')
        if value.get('database') != database.name or type(value.get('bytes')) is not int or value['bytes'] <= 0:
            raise ValueError('Invalid backup manifest')
        regular(database)
        if database.stat().st_size != value['bytes'] or digest(database) != value.get('sha256'):
            raise ValueError('Backup digest mismatch; retention refused')
        created = datetime.fromisoformat(value['createdUtc'])
        if created.tzinfo != timezone.utc: raise ValueError('Expected UTC backup time')
        if value.get('schema') != inspect_database(database): raise ValueError('Backup schema mismatch')
        records.append((created, value, manifest, database))
    return records


def prune(directory, marker, keep, newest=None):
    if type(keep) is not int or keep < 1: raise ValueError('Retention must keep at least one completed backup')
    # Validate the whole eligible inventory before deleting anything.
    records = sorted(inventory(directory, marker), key=lambda r: (r[0], r[1]['id']), reverse=True)
    retained = [r for r in records if r[1]['id'] == newest]
    retained += [r for r in records if r[1]['id'] != newest][:max(0, keep-len(retained))]
    kept = {r[1]['id'] for r in retained}
    deleted = []
    for _, value, manifest, database in records:
        if value['id'] in kept: continue
        # Recheck paths and bytes immediately before touching this owned pair.
        regular(manifest); regular(database)
        if digest(database) != value['sha256']: raise ValueError('Backup changed before retention')
        manifest.unlink()
        # A crash here can leave an unmanifested DB, never a falsely completed pair.
        # Orphans are deliberately retained for operator inspection, not auto-deleted.
        database.unlink()
        deleted.append(value['id'])
    return deleted


def snapshot(directory, marker, database, secret, distribution, java_home, timeout=300):
    database, secret = database.resolve(), secret.resolve()
    regular(database); regular(secret)
    if source_id(database) != marker['sourceId']: raise ValueError('Source database does not match this backup set')
    if secret.stat().st_size != 32: raise ValueError('Expected the matching 32-byte server secret')
    distribution = local_directory(distribution)
    library = local_directory(distribution/'lib')
    jars = sorted(library.glob('*.jar'))
    if not jars: raise ValueError('Server distribution has no jars')
    catalog = [{'name': p.name, 'sha256': digest(regular(p))} for p in jars]
    java = regular(Path(java_home).resolve()/'bin'/('java.exe' if os.name == 'nt' else 'java'))
    identifier = uuid.uuid4().hex
    destination = directory/f'xallor-{identifier}.db'
    env = dict(os.environ)
    for key in ('JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS', 'CLASSPATH'):
        env.pop(key, None)
    # Direct executable/list argv avoids a Windows batch shell for operator paths.
    completed = subprocess.run([str(java), '-Xmx256m', '-cp', str(library/'*'),
        'com.xallor.server.ServerMainKt', '--backup', str(database), str(destination), str(secret)],
        stdin=subprocess.DEVNULL, capture_output=True, timeout=timeout, env=env)
    if completed.returncode != 0: raise RuntimeError('Shipped backup command failed; no completed manifest published')
    schema = inspect_database(destination)
    value = dict(format=1, id=identifier, setId=marker['setId'], database=destination.name,
        createdUtc=datetime.now(timezone.utc).isoformat(), bytes=destination.stat().st_size,
        sha256=digest(destination), schema=schema, distributionLibraries=catalog)
    publish_json(directory/f'xallor-{identifier}.json', value)
    return value


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('operation', choices=('init', 'backup', 'verify', 'prune'))
    parser.add_argument('--directory', required=True, type=Path)
    parser.add_argument('--database', type=Path)
    parser.add_argument('--secret-file', type=Path)
    parser.add_argument('--distribution', type=Path)
    parser.add_argument('--java-home', type=Path, default=os.environ.get('JAVA_HOME'))
    parser.add_argument('--keep', type=int, help='Opt-in retention count, at least one; otherwise nothing is pruned')
    args = parser.parse_args()
    result = dict(passed=False, backupCommitted=False)
    try:
        directory = local_directory(args.directory)
        if args.operation == 'init':
            if args.database is None: raise ValueError('init requires --database')
            initialize(directory, args.database)
        else:
            marker = read_marker(directory)
            with locked(directory):
                if args.operation == 'backup':
                    if None in (args.database, args.secret_file, args.distribution, args.java_home):
                        raise ValueError('backup requires database, secret, distribution and JAVA_HOME')
                    if args.keep is not None and args.keep < 1: raise ValueError('Retention must be positive')
                    value = snapshot(directory, marker, args.database, args.secret_file, args.distribution, args.java_home)
                    result.update(backupCommitted=True, backup=value['database'], sha256=value['sha256'])
                    result['pruned'] = prune(directory, marker, args.keep, newest=value['id']) if args.keep is not None else []
                elif args.operation == 'prune':
                    result['pruned'] = prune(directory, marker, args.keep)
                else:
                    result['verified'] = len(inventory(directory, marker))
                    if not result['verified']: raise ValueError('No completed backup is available')
        result['passed'] = True
    except Exception as error:
        # No child stdout, raw command, DB contents or secrets in scheduler logs.
        result['error'] = type(error).__name__
    print(json.dumps(result, ensure_ascii=False))
    if not result['passed']: raise SystemExit(1)
