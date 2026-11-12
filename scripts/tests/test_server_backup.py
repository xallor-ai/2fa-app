from datetime import datetime, timezone, timedelta
from contextlib import closing
import json
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest
import uuid

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import server_backup as backup


class BackupPolicyTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.base = Path(self.temp.name).resolve()
        self.source = self.base/'source.db'
        self.source.write_bytes(b'public source fixture')
        self.directory = self.base/'backups'; self.directory.mkdir()
        self.marker = backup.initialize(self.directory, self.source)

    def pair(self, age=0):
        identifier = uuid.uuid4().hex
        db = self.directory/f'xallor-{identifier}.db'
        with closing(sqlite3.connect(db)) as connection, connection:
            connection.executescript('PRAGMA user_version=2; CREATE TABLE public_fixture(value); INSERT INTO public_fixture VALUES(42);')
        record = dict(format=1, id=identifier, setId=self.marker['setId'], database=db.name,
            createdUtc=(datetime.now(timezone.utc)-timedelta(days=age)).isoformat(),
            bytes=db.stat().st_size, sha256=backup.digest(db), schema=2)
        manifest = db.with_suffix('.json'); backup.publish_json(manifest, record)
        return db, manifest, record

    def test_init_does_not_claim_or_overwrite_existing_directory(self):
        original = (self.directory/backup.MARKER).read_bytes()
        with self.assertRaises(ValueError): backup.initialize(self.directory, self.source)
        self.assertEqual(original, (self.directory/backup.MARKER).read_bytes())
        self.assertEqual(self.marker, backup.read_marker(self.directory))

    def test_exclusive_publication_never_overwrites_and_removes_own_pending_file(self):
        target = self.directory/'public.json'; target.write_text('keep me', encoding='utf-8')
        with self.assertRaises(FileExistsError): backup.publish_json(target, dict(value=42))
        self.assertEqual('keep me', target.read_text(encoding='utf-8'))
        self.assertFalse(list(self.directory.glob('.pending-*')))

    def test_retention_keeps_count_and_unmanaged_files(self):
        old = self.pair(3); self.pair(2); newest = self.pair(1)
        orphan = self.directory/'unmanifested.db'; orphan.write_bytes(b'never auto delete')
        with backup.locked(self.directory):
            self.assertEqual([old[2]['id']], backup.prune(self.directory, self.marker, 2, newest[2]['id']))
        self.assertFalse(old[0].exists()); self.assertFalse(old[1].exists()); self.assertTrue(orphan.exists())
        self.assertEqual(2, len(backup.inventory(self.directory, self.marker)))

    def test_new_snapshot_survives_clock_rollback(self):
        future = self.pair(-20); newest = self.pair(0)
        backup.prune(self.directory, self.marker, 1, newest[2]['id'])
        self.assertTrue(newest[0].exists()); self.assertFalse(future[0].exists())

    def test_whole_inventory_is_checked_before_any_deletion(self):
        pairs = [self.pair(4), self.pair(3), self.pair(2)]
        pairs[-1][0].write_bytes(b'corrupt database')
        with self.assertRaises(ValueError): backup.prune(self.directory, self.marker, 1)
        self.assertTrue(all(p.exists() for pair in pairs for p in pair[:2]))

    def test_foreign_manifest_and_path_traversal_are_never_pruned(self):
        db, manifest, record = self.pair()
        for changed in [dict(record, setId=uuid.uuid4().hex), dict(record, database='../source.db')]:
            manifest.write_text(json.dumps(changed), encoding='utf-8')
            with self.assertRaises(ValueError): backup.prune(self.directory, self.marker, 1)
            self.assertTrue(db.exists()); self.assertTrue(self.source.exists())

    def test_bad_policy_or_missing_database_never_deletes_another_backup(self):
        db, manifest, _ = self.pair()
        for keep in [None, 0, -1, True]:
            with self.assertRaises(ValueError): backup.prune(self.directory, self.marker, keep)
        self.assertTrue(db.exists()); db.unlink()
        with self.assertRaises(ValueError): backup.inventory(self.directory, self.marker)
        self.assertTrue(manifest.exists())

    def test_database_integrity_and_schema_are_checked(self):
        db, _, _ = self.pair()
        with closing(sqlite3.connect(db)) as connection, connection: connection.execute('PRAGMA user_version=99')
        with self.assertRaises(ValueError): backup.inspect_database(db)
        db.write_bytes(b'not sqlite')
        with self.assertRaises(sqlite3.DatabaseError): backup.inspect_database(db)

    def test_two_real_processes_cannot_own_the_set_lock(self):
        code = "import sys;from pathlib import Path;sys.path.insert(0,sys.argv[1]);import server_backup as b\nwith b.locked(Path(sys.argv[2])):\n print('READY',flush=True);sys.stdin.read(1)"
        process = subprocess.Popen([sys.executable, '-u', '-c', code, str(Path(backup.__file__).parent), str(self.directory)],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        try:
            self.assertEqual('READY', process.stdout.readline().strip())
            with self.assertRaises(OSError):
                with backup.locked(self.directory): self.fail('Concurrent backup lock was acquired')
            process.communicate('x', timeout=10); self.assertEqual(0, process.returncode)
        finally:
            if process.poll() is None: process.kill(); process.communicate(timeout=10)

    def test_linked_manifest_is_rejected_when_host_supports_links(self):
        db, manifest, _ = self.pair(); outside = self.base/'outside.json'; manifest.rename(outside)
        try: manifest.symlink_to(outside)
        except OSError:
            outside.rename(manifest)
            self.skipTest('Host does not permit creating a symlink')
        try:
            with self.assertRaises(ValueError): backup.inventory(self.directory, self.marker)
            self.assertTrue(outside.exists()); self.assertTrue(db.exists())
        finally: manifest.unlink()
