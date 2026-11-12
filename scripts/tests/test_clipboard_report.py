import base64
import hashlib
import importlib.util
import json
from pathlib import Path
import unittest

spec=importlib.util.spec_from_file_location('clipboard_process',Path(__file__).resolve().parents[1]/'android-clipboard-process-tests.py')
clipboard=importlib.util.module_from_spec(spec)
spec.loader.exec_module(clipboard)


class ClipboardReportTests(unittest.TestCase):
    def fixture(self, **changes):
        report=dict(passed=True,cleanupOnlyKnownFixture=True,boundary='death')
        report.update(changes)
        data=json.dumps(report).encode()
        return data,base64.b64encode(data),hashlib.sha256(data).hexdigest()

    def test_valid_device_bytes_are_preserved(self):
        data,wire,digest=self.fixture()
        self.assertEqual(data,clipboard.verified_driver_report(b'\n'+wire+b'\r\n',digest,'death',True))

    def test_missing_or_corrupt_transport_cannot_pass(self):
        _,wire,digest=self.fixture()
        for payload,checksum in [(b'',digest),(b'!!!',digest),(wire,'0'*64),(wire,'not-a-digest')]:
            with self.subTest(payload=bool(payload),checksum=checksum):
                with self.assertRaises(ValueError):
                    clipboard.verified_driver_report(payload,checksum,'death',True)

    def test_failed_cleanup_wrong_boundary_and_truthy_strings_cannot_pass(self):
        for changes in [dict(passed=False),dict(cleanupOnlyKnownFixture=False),dict(boundary='background'),dict(passed='true'),dict(cleanupOnlyKnownFixture='true')]:
            with self.subTest(changes=changes):
                _,wire,digest=self.fixture(**changes)
                with self.assertRaises(ValueError):
                    clipboard.verified_driver_report(wire,digest,'death',True)

    def test_missing_fields_or_wrong_json_root_cannot_pass(self):
        for report in [{},[],True]:
            data=json.dumps(report).encode()
            with self.subTest(report=report):
                with self.assertRaises(ValueError):
                    clipboard.verified_driver_report(base64.b64encode(data),hashlib.sha256(data).hexdigest(),'death',True)

    def test_failed_run_keeps_verified_failure_bytes_without_claiming_success(self):
        data,wire,digest=self.fixture(passed=False,cleanupOnlyKnownFixture=False)
        self.assertEqual(data,clipboard.verified_driver_report(wire,digest,'death',False))


if __name__=='__main__':unittest.main()
