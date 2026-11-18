"""Shared harness boundaries; no actual ADB, emulator or backend."""
import hashlib
import io
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from android_test_harness import Device,PACKAGE


class SharedHarnessTest(unittest.TestCase):
    def device(self,root):
        device=Device('unused-adb','unused-emulator','xallor_fixture',5554,1024,root/'android')
        device.run=Mock(side_effect=AssertionError('Raw ADB fallback is forbidden'))
        return device

    def test_unstarted_push_always_uses_scoped_binary_transfer(self):
        with tempfile.TemporaryDirectory() as folder:
            device=self.device(Path(folder));device.scoped.write_private=Mock()
            data=b'\x00\xff\r\npublic fixture'
            device.push('files/account-http-input.json',data)
            device.scoped.write_private.assert_called_once_with(PACKAGE,'files/account-http-input.json',data,timeout=30)
            device.run.assert_not_called()

    def test_unstarted_pull_preserves_png_bytes_and_checksum(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder);device=self.device(root)
            data=b'\x89PNG\r\n\x1a\n\x00\xff\r\n'
            device.scoped.read_private=Mock(return_value=data)
            target=root/'result.png'
            self.assertEqual(data,device.pull('files/test-evidence/result.png',target,timeout=7))
            self.assertEqual(data,target.read_bytes())
            self.assertEqual(hashlib.sha256(data).hexdigest()+'\n',(root/'result.png.sha256').read_text())
            device.scoped.read_private.assert_called_once_with(PACKAGE,'files/test-evidence/result.png',timeout=7)
            device.run.assert_not_called()

    def test_selector_is_read_through_shared_read_only_policy(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder);device=self.device(root)
            data=b'public selector\r\n';device.scoped.read_private=Mock(return_value=data)
            self.assertEqual(data,device.pull('no_backup/active-vault',root/'selector.bin'))
            device.scoped.read_private.assert_called_once_with(PACKAGE,'no_backup/active-vault',timeout=60)
            with self.assertRaises(AssertionError):device.push('no_backup/active-vault',b'forbidden')

    def test_invalid_paths_are_rejected_before_any_transfer(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder);device=self.device(root);device.scoped.run=Mock()
            for path in ('files/../outside','private.json','files/a;command'):
                with self.subTest(path=path),self.assertRaises((AssertionError,ValueError)):
                    device.push(path,b'fixture')
                with self.subTest(path=path),self.assertRaises(ValueError):
                    device.pull(path,root/'rejected.bin')
            device.run.assert_not_called();device.scoped.run.assert_not_called()

    def test_unverified_or_invalid_png_bytes_are_not_published(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder);device=self.device(root);target=root/'rejected.png'
            device.scoped.read_private=Mock(side_effect=ValueError('Device test bytes differ'))
            with self.assertRaises(ValueError):device.pull('files/test-evidence/x.png',target)
            self.assertFalse(target.exists());self.assertFalse((root/'rejected.png.sha256').exists())
            device.scoped.read_private=Mock(return_value=b'not a PNG')
            with self.assertRaises(AssertionError):device.pull('files/test-evidence/x.png',target)
            self.assertFalse(target.exists());self.assertFalse((root/'rejected.png.sha256').exists())

    def test_completed_barrier_is_collected_after_observation_timeout_and_worker_exit(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder);device=self.device(root);device.phase='online-a'
            device.process=Mock();device.process.poll.return_value=None
            device.worker=Mock();device.worker.poll.return_value=0
            observations=[subprocess.TimeoutExpired('read-only probe',1),subprocess.CompletedProcess([],0,b'',b'')]
            def observe(*args,**kwargs):
                if args[-3:-1]!=('test','-f'):raise AssertionError('Raw ADB fallback is forbidden')
                value=observations.pop(0)
                if isinstance(value,Exception):raise value
                return value
            device.run=Mock(side_effect=observe)
            device.scoped.read_private=Mock(return_value=json.dumps(dict(phase='online-a',stage='final')).encode())
            self.assertEqual('final',device.wait('final')['stage'])
            self.assertIn('same handles retained',(device.output/'barrier-observations.log').read_text())
            self.assertEqual(0,device.worker.poll())

    def test_unstarted_close_writes_failed_business_receipt_without_adb(self):
        with tempfile.TemporaryDirectory() as folder:
            device=self.device(Path(folder));log=io.StringIO();device.logs.append(log)
            device.close()
            report=json.loads((device.output/'receipt.json').read_text())
            self.assertFalse(report['passed']);self.assertTrue(report['emulatorStopped'])
            self.assertTrue(log.closed);device.run.assert_not_called()

    def test_launcher_exit_does_not_hide_failed_owned_tree_receipt(self):
        with tempfile.TemporaryDirectory() as folder:
            device=self.device(Path(folder));device.process=Mock(pid=123);device.process.poll.return_value=0
            device.emulator_owner=Mock()
            device.emulator_owner.close.return_value=dict(stopped=False,descendantObserved=True,remaining=[123],errors=[])
            device.close()
            report=json.loads((device.output/'receipt.json').read_text())
            self.assertFalse(report['passed']);self.assertFalse(report['emulatorStopped'])
            self.assertEqual([123],report['emulatorResourceReceipt']['remaining'])
