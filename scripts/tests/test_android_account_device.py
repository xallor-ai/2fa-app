from pathlib import Path
import sys,tempfile,unittest,subprocess
from unittest.mock import patch
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from android_account_device import AccountDevice

class AccountDeviceTest(unittest.TestCase):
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
