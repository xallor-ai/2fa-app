"""Shared resource boundaries; no actual ADB/device or external service."""
import base64
import hashlib
import io
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from android_test_resources import Device, OwnedEmulator, OwnedHostProcess


class DeviceTest(unittest.TestCase):
    def test_targeted_release_keeps_other_owned_routes_and_can_reacquire(self):
        device=Device('adb','emulator-5554')
        device.reverse_owned.update({'tcp:5000':'tcp:6000','tcp:5001':'tcp:6001'})
        device.text=Mock(side_effect=['serial tcp:5000 tcp:6000\n','',''])
        device.remove_reverse(5000)
        self.assertEqual({'tcp:5001':'tcp:6001'},device.reverse_owned)
        device.text=Mock(side_effect=['','','serial tcp:5000 tcp:6000\n'])
        device.ensure_reverse(5000,6000)
        self.assertEqual({'tcp:5000':'tcp:6000','tcp:5001':'tcp:6001'},device.reverse_owned)

    def test_reverse_timeout_keeps_uncertain_mapping_unowned_and_never_deletes_peer(self):
        device=Device('adb','emulator-5554')
        device.text=Mock(side_effect=['',subprocess.TimeoutExpired('reverse',1)])
        with self.assertRaises(subprocess.TimeoutExpired):device.ensure_reverse(5000,6000)
        self.assertEqual({},device.reverse_owned)
        self.assertEqual(('reverse','--no-rebind','tcp:5000','tcp:6000'),device.text.call_args.args)
        device.text=Mock(return_value='serial tcp:5000 tcp:6000\n')
        with self.assertRaises(RuntimeError):device.remove_reverse()
        self.assertNotIn(('reverse','--remove','tcp:5000'),[c.args for c in device.text.call_args_list])

    def test_write_uses_encoded_stdin_and_only_cleans_its_unique_temporary_path(self):
        device=Device('adb','emulator-5554');data=b'\x00\xff\r\n\x80'
        checksum=hashlib.sha256(data).hexdigest()
        device.run=Mock(side_effect=[subprocess.CompletedProcess([],0,b'',b''),
            subprocess.CompletedProcess([],0,(checksum+' file').encode(),b''),subprocess.CompletedProcess([],0,b'',b'')])
        device.write_private('com.xallor.app.debug','files/input.json',data,timeout=120)
        commands=device.run.call_args_list
        self.assertEqual(base64.b64encode(data),commands[0].kwargs['input'])
        self.assertEqual(120,commands[0].kwargs['timeout'])
        temporary=commands[2].args[-1]
        self.assertTrue(temporary.startswith('files/input.json.tmp-'))
        self.assertIn(temporary,commands[0].args[-1])

    def test_primary_transfer_failure_is_not_hidden_by_temporary_cleanup_failure(self):
        device=Device('adb','emulator-5554');device.run=Mock(side_effect=[OSError('primary'),OSError('cleanup')])
        with self.assertRaisesRegex(RuntimeError,'cleanup failed') as failure:device.write_private('com.xallor.app.debug','files/input.json',b'x')
        self.assertIsInstance(failure.exception.__cause__, OSError)

    def test_private_transfer_is_binary_and_hash_checked_before_publication(self):
        device = Device('adb', 'emulator-5554')
        data = b'\x89PNG\r\n\x1a\n\x00\xff\r\n'
        checksum = hashlib.sha256(data).hexdigest()
        device.run = Mock(side_effect=[subprocess.CompletedProcess([], 0, base64.b64encode(data), b''),
                                      subprocess.CompletedProcess([], 0, (checksum+' file').encode(), b'')])
        self.assertEqual(data, device.read_private('com.xallor.app.debug', 'files/test-evidence/qr.png'))
        device.run = Mock(side_effect=[subprocess.CompletedProcess([], 0, base64.b64encode(data), b''),
                                      subprocess.CompletedProcess([], 0, b'0'*64+b' file', b'')])
        with self.assertRaises(ValueError):device.read_private('com.xallor.app.debug', 'files/test-evidence/qr.png')

    def test_private_paths_and_package_are_rejected_before_any_adb_call(self):
        device = Device('adb', 'emulator-5554');device.run=Mock()
        for package,path in [('com.xallor.app','files/x'),('com.xallor.app.debug','files/../outside'),
                             ('com.xallor.device.tests','/data/data/x'),('bad;command','files/x')]:
            with self.assertRaises(ValueError):device.write_private(package,path,b'public fixture')
        device.run.assert_not_called()

    def test_reverse_cleanup_refuses_replaced_mapping_and_keeps_its_ownership(self):
        device=Device('adb','emulator-5554')
        device.text=Mock(side_effect=['', '', 'serial tcp:5000 tcp:6000\n', 'serial tcp:5000 tcp:6001\n'])
        device.ensure_reverse(5000,6000)
        with self.assertRaises(RuntimeError):device.remove_reverse()
        self.assertNotIn(('reverse','--remove','tcp:5000'),[call.args for call in device.text.call_args_list])


class OwnedEmulatorTest(unittest.TestCase):
    def test_tracker_failure_stops_original_handle_but_never_certifies_unknown_descendants(self):
        process=subprocess.Popen([sys.executable,'-c','import time; time.sleep(120)'],
            creationflags=subprocess.CREATE_NO_WINDOW if os.name=='nt' else 0)
        owner=OwnedEmulator()
        try:
            with patch('android_test_resources.subprocess.Popen',return_value=process), \
                 patch('android_test_resources.OwnedProcessTree',side_effect=RuntimeError('Public fixture tracker failure')):
                with self.assertRaises(RuntimeError):owner.start(['public-emulator'],io.StringIO())
            report=owner.close()
            self.assertIsNotNone(process.poll())
            self.assertFalse(report['stopped'])
            self.assertFalse(report['descendantObserved'])
        finally:
            if process.poll() is None:process.kill();process.wait(timeout=5)

    def test_verified_process_tree_receipt_is_required_even_when_launcher_has_exited(self):
        process=Mock();process.poll.return_value=0
        tree=Mock();tree.close.return_value=dict(stopped=False,descendantObserved=True,remaining=[123],errors=[])
        owner=OwnedEmulator();owner.process=process;owner.tree=tree
        report=owner.close()
        tree.close.assert_called_once()
        self.assertFalse(report['stopped'])
        self.assertEqual([123],report['remaining'])

class OwnedHostProcessTest(unittest.TestCase):
    def test_launcher_exit_is_not_descendant_cleanup(self):
        process=Mock();process.poll.return_value=0
        report=OwnedHostProcess(process,'instrumentation').close()
        self.assertTrue(report['stopped']);self.assertFalse(report['descendantObserved'])

    def test_timeout_escalates_and_preserves_failed_receipt(self):
        process=Mock();process.poll.return_value=None
        process.wait.side_effect=[subprocess.TimeoutExpired('owned',1)]*3
        errors=[];report=OwnedHostProcess(process,'file-gate').close(errors,timeout=0)
        self.assertTrue(process.terminate.called);self.assertTrue(process.kill.called)
        self.assertFalse(report['stopped']);self.assertTrue(errors)
