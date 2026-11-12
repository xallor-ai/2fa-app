"""Metadata-only parser and real filesystem regression; no JVM test execution claim."""
import contextlib
import importlib.util
import io
import json
import os
from pathlib import Path
import shutil
import struct
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location('junit_shape_audit', Path(__file__).resolve().parents[1] / 'audit-junit-discovery.py')
audit = importlib.util.module_from_spec(spec)
spec.loader.exec_module(audit)


def metadata(descriptor):
    """Minimal class metadata for the reader; not a loadable/executable test."""
    u2 = lambda n: struct.pack('>H', n)
    u4 = lambda n: struct.pack('>I', n)
    strings = ['Example', 'java/lang/Object', 'sample', descriptor,
               'RuntimeVisibleAnnotations', 'Lorg/junit/jupiter/api/Test;']
    pool = b''.join(b'\x01' + u2(len(s.encode())) + s.encode() for s in strings)
    payload = u2(1) + u2(6) + u2(0)
    return (u4(0xCAFEBABE) + u2(0) + u2(61) + u2(7) + pool
            + u2(1) + u2(0) + u2(0) + u2(0) + u2(0) + u2(1)
            + u2(1) + u2(3) + u2(4) + u2(1) + u2(5) + u4(len(payload)) + payload + u2(0))


class JUnitPathTests(unittest.TestCase):
    def test_local_extended_path(self):
        self.assertEqual(audit.extended_windows_path('C:\\repo\\tests'), '\\\\?\\C:\\repo\\tests')

    def test_unc_extended_path(self):
        self.assertEqual(audit.extended_windows_path('\\\\host\\share\\repo'), '\\\\?\\UNC\\host\\share\\repo')

    def test_extended_path_is_not_prefixed_twice(self):
        value = '\\\\?\\C:\\repo\\tests'
        self.assertEqual(audit.extended_windows_path(value), value)

    def scan_long_tree(self, descriptor):
        with tempfile.TemporaryDirectory(prefix='xallor-junit-path-') as temp:
            ordinary = Path(temp).resolve() / ('directory-' + 'a' * 130)
            disk = Path(audit.extended_windows_path(str(ordinary))) if os.name == 'nt' else ordinary
            try:
                target = disk / 'core/example/build/classes/kotlin/test' / ('Nested' + 'b' * 110 + '.class')
                self.assertGreater(len(str(target)), 260)
                target.parent.mkdir(parents=True)
                target.write_bytes(metadata(descriptor))
                output = io.StringIO()
                with patch.object(audit, '__file__', str(ordinary / 'scripts/audit-junit-discovery.py')), contextlib.redirect_stdout(output):
                    result = audit.main()
                return result, json.loads(output.getvalue())
            finally:
                # Only remove this test's freshly created subtree, using the
                # same long-path API; TemporaryDirectory removes its own parent.
                if disk.exists():
                    self.assertEqual(ordinary.parent, Path(temp).resolve())
                    shutil.rmtree(disk)

    def test_real_long_tree_reads_void_metadata(self):
        result, report = self.scan_long_tree('()V')
        self.assertFalse(result)
        self.assertEqual((report['compiledClasses'], report['annotatedMethods'], report['invalidMethods']), (1, 1, []))

    def test_real_long_tree_still_rejects_non_void(self):
        result, report = self.scan_long_tree('()Ljava/lang/String;')
        self.assertTrue(result)
        self.assertEqual(len(report['invalidMethods']), 1)
        self.assertTrue(report['invalidMethods'][0]['file'].startswith('core/example/'))
