from pathlib import Path
import sys,tempfile,unittest,subprocess
from unittest.mock import Mock,patch
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from android_account_device import AccountDevice

class AccountDeviceTest(unittest.TestCase):
    def test_reverse_creation_is_no_rebind_and_requires_exact_readback(self):
        device=AccountDevice(Path('adb'),'emulator-5554')
        device.call=Mock(side_effect=['','', 'serial tcp:5000 tcp:6000\n'])
        device.ensure_reverse(5000,6000)
        self.assertIn(('reverse','--no-rebind','tcp:5000','tcp:6000'),[c.args for c in device.call.call_args_list])
        self.assertEqual({'tcp:5000':'tcp:6000'},device.reverse_owned)
        wrong=AccountDevice(Path('adb'),'emulator-5554')
        wrong.call=Mock(side_effect=['','', 'serial tcp:5000 tcp:6001\n'])
        with self.assertRaises(RuntimeError):wrong.ensure_reverse(5000,6000)
        self.assertEqual({},wrong.reverse_owned)

    def test_reverse_remove_success_requires_absence_and_retains_failed_ownership(self):
        device=AccountDevice(Path('adb'),'emulator-5554')
        device.reverse_owned['tcp:5000']='tcp:6000'
        device.call=Mock(side_effect=['serial tcp:5000 tcp:6000\n','','serial tcp:5000 tcp:6000\n'])
        with self.assertRaises(RuntimeError):device.remove_reverse()
        self.assertIn('tcp:5000',device.reverse_owned)

    def test_reverse_peer_replacement_is_never_removed(self):
        device=AccountDevice(Path('adb'),'emulator-5554')
        device.reverse_owned['tcp:5000']='tcp:6000'
        device.call=Mock(return_value='serial tcp:5000 tcp:6001\n')
        with self.assertRaises(RuntimeError):device.remove_reverse()
        self.assertNotIn(('reverse','--remove','tcp:5000'),[c.args for c in device.call.call_args_list])

    def test_reverse_close_is_idempotent_after_verified_absence(self):
        device=AccountDevice(Path('adb'),'emulator-5554')
        device.reverse_owned['tcp:5000']='tcp:6000'
        device.call=Mock(side_effect=['serial tcp:5000 tcp:6000\n','',''])
        device.remove_reverse();device.remove_reverse()
        self.assertEqual({},device.reverse_owned)
        self.assertEqual(3,device.call.call_count)

    def test_uncertain_create_never_adopts_matching_peer_during_cleanup(self):
        device=AccountDevice(Path('adb'),'emulator-5554')
        device.call=Mock(side_effect=['',TimeoutError('request response lost')])
        with self.assertRaises(TimeoutError):device.ensure_reverse(5000,6000)
        self.assertEqual({},device.reverse_owned)
        device.call=Mock(return_value='serial tcp:5000 tcp:6000\n')
        with self.assertRaises(RuntimeError):device.remove_reverse()
        self.assertNotIn(('reverse','--remove','tcp:5000'),[c.args for c in device.call.call_args_list])

    def test_driver_paths_cannot_escape_its_private_bridge_or_evidence(self):
        device=AccountDevice(Path('adb'),'emulator-5554')
        with patch('android_account_device.subprocess.run') as run:
            for path in ('../outside','files/../account-bridge/x','files/account-bridge/a;echo','/data/data/com.xallor.app/files/x','files/account-bridge/a\\x'):
                with self.subTest(path=path),self.assertRaises(ValueError):device.read_driver(path)
            self.assertFalse(run.called)
    def test_missing_file_is_distinguished_from_permission_failure(self):
        device=AccountDevice(Path('adb'),'emulator-5554')
        with patch('android_account_device.subprocess.run',return_value=subprocess.CompletedProcess([],1,b'',b'cat: No such file')):
            self.assertIsNone(device.read_driver('files/account-bridge/case/request.json'))
        with patch('android_account_device.subprocess.run',return_value=subprocess.CompletedProcess([],1,b'',b'private-sensitive-value')):
            with self.assertRaises(RuntimeError) as error:device.read_driver('files/account-bridge/case/request.json')
            self.assertNotIn('private-sensitive-value',str(error.exception))
    def test_oversized_driver_reply_is_rejected(self):
        device=AccountDevice(Path('adb'),'emulator-5554')
        with patch('android_account_device.subprocess.run',return_value=subprocess.CompletedProcess([],0,b'x'*4097,b'')):
            with self.assertRaises(ValueError):device.read_driver('files/account-bridge/case/request.json',limit=4096)
