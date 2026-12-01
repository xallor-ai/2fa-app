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
from android_test_resources import Device, OwnedEmulator, OwnedHostProcess, bind_owned_emulator_tree, clear_debug_application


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


class BindOwnedEmulatorTreeTest(unittest.TestCase):
    def test_single_process_emulator_owns_the_surviving_root(self):
        process=Mock();process.pid=4242;process.poll.return_value=None
        root=Mock();root.pid=4242;root.create_time.return_value=10.0;root.is_running.return_value=True
        root.status.return_value='running';root.children.return_value=[]
        with patch('owned_process_tree.psutil.Process',return_value=root):
            tree=bind_owned_emulator_tree(process,wait=0)
        self.assertFalse(tree.require_descendant)
        self.assertEqual(4242,tree.root.pid)

    def test_launcher_with_qemu_child_keeps_descendant_requirement(self):
        process=Mock();process.pid=100;process.poll.return_value=None
        parent=Mock();parent.pid=100;parent.create_time.return_value=1.0;parent.is_running.return_value=True
        parent.status.return_value='running'
        child=Mock();child.pid=101;child.create_time.return_value=1.1;child.is_running.return_value=True
        child.ppid.return_value=100;child.status.return_value='running';child.children.return_value=[]
        parent.children.return_value=[child]
        with patch('owned_process_tree.psutil.Process',side_effect=lambda pid: parent if pid==100 else child):
            tree=bind_owned_emulator_tree(process,wait=0)
        self.assertTrue(tree.require_descendant)
        self.assertIn(101,tree.identities)


class ClearDebugApplicationTest(unittest.TestCase):
    def test_unreadable_private_storage_is_not_proof_of_empty_storage(self):
        for message in ('error: device offline', 'run-as: package not debuggable', 'Permission denied'):
            def fake_run(argv, **kwargs):
                if 'clear' in argv:
                    return subprocess.CompletedProcess(argv, 0, 'Success\n', '')
                if 'run-as' in argv:
                    return subprocess.CompletedProcess(argv, 1, '', message)
                return subprocess.CompletedProcess(argv, 0, '', '')
            with self.subTest(message=message), patch('android_test_resources.subprocess.run', side_effect=fake_run):
                with self.assertRaisesRegex(RuntimeError, 'private storage'):
                    clear_debug_application('adb', 'emulator-5554', 'com.xallor.app.debug')

    def test_clear_nonzero_exit_cannot_pass_with_success_text(self):
        with patch('android_test_resources.subprocess.run', return_value=subprocess.CompletedProcess([], 1, 'Success', '')):
            with self.assertRaises(RuntimeError):
                clear_debug_application('adb', 'emulator-5554', 'com.xallor.app.debug')

    def test_force_stop_then_clear_and_wait_until_vault_files_are_gone(self):
        calls=[]
        def fake_run(argv,**kwargs):
            calls.append(tuple(argv[3:]))
            if list(argv[4:6])==['pm','clear']:
                return subprocess.CompletedProcess(argv,0,'Success\n','')
            if argv[-1]=='no_backup':
                leftover='vault.bin\nvault-state\n' if len([c for c in calls if c[-1]=='no_backup'])<2 else ''
                return subprocess.CompletedProcess(argv,0,leftover,'')
            return subprocess.CompletedProcess(argv,0,'','')
        with patch('android_test_resources.subprocess.run',side_effect=fake_run), \
             patch('android_test_resources.time.sleep',lambda *_: None):
            clear_debug_application('adb','emulator-5554','com.xallor.app.debug')
        self.assertEqual(('shell','am','force-stop','com.xallor.app.debug'),calls[0])
        self.assertEqual(('shell','pm','clear','com.xallor.app.debug'),calls[1])
        self.assertGreaterEqual(sum(1 for c in calls if c[-1]=='no_backup'),2)

    def test_pm_clear_without_success_fails_before_waiting(self):
        def fake_run(argv,**kwargs):
            if list(argv[4:6])==['pm','clear']:
                return subprocess.CompletedProcess(argv,1,'','failed')
            return subprocess.CompletedProcess(argv,0,'','')
        with patch('android_test_resources.subprocess.run',side_effect=fake_run):
            with self.assertRaisesRegex(RuntimeError,'pm clear failed'):
                clear_debug_application('adb','emulator-5554','com.xallor.app.debug')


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
