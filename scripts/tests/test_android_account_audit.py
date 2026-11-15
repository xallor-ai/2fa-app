import sys,socket,unittest
from pathlib import Path
from unittest.mock import Mock,patch
import psutil
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from android_account_audit import exit_observation

class AccountAuditTest(unittest.TestCase):
    def test_hidden_name_or_inaccessible_listener_table_cannot_prove_exit(self):
        process=Mock();process.info={'pid':12345,'name':None};process.name.side_effect=psutil.AccessDenied(12345)
        self.assertFalse(exit_observation(ports=(),processes=[process])['passed'])
        with patch('android_account_audit.psutil.net_connections',side_effect=psutil.AccessDenied()):
            self.assertFalse(exit_observation(ports=(5554,),processes=[])['passed'])
    def test_unnamed_process_needs_explicit_kernel_identity(self):
        process=Mock();process.info={'pid':140,'name':None};process.name.return_value='';process.is_running.return_value=True
        with patch('android_account_audit.secure_system_process',return_value=False):
            self.assertFalse(exit_observation(ports=(),processes=[process])['passed'])
        with patch('android_account_audit.secure_system_process',return_value=True):
            report=exit_observation(ports=(),processes=[process])
            self.assertTrue(report['passed']);self.assertEqual(140,report['kernelProcessExceptions'][0]['pid'])
    def test_live_console_is_not_mistaken_for_complete_exit(self):
        with socket.socket() as listener:
            listener.bind(('127.0.0.1',0));listener.listen()
            report=exit_observation((listener.getsockname()[1],),processes=[])
        self.assertFalse(report['passed']);self.assertEqual(1,len(report['openPorts']))
    def test_observed_emulator_fails_without_sending_signals(self):
        process=Mock();process.info={'pid':12345,'name':'qemu-system-x86_64.exe','create_time':100}
        report=exit_observation(ports=(),processes=[process])
        self.assertFalse(report['passed']);self.assertEqual(12345,report['remaining'][0]['pid'])
        self.assertFalse(process.mock_calls)
