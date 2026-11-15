from pathlib import Path
import sys,tempfile,unittest
from unittest.mock import Mock,patch
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from android_account_environment import AccountEnvironment

class AccountEnvironmentTest(unittest.TestCase):
    def test_observed_tree_exit_without_host_exit_cannot_pass(self):
        with tempfile.TemporaryDirectory() as temp:
            environment=AccountEnvironment.__new__(AccountEnvironment)
            environment.output=Path(temp);environment.stream=None;environment.process=Mock()
            environment.tree=Mock();environment.tree.close.return_value={'stopped':True}
            environment.before=[];environment.report={}
            with patch('android_account_environment.exit_observation',return_value={'passed':False,'openPorts':[5554]}):
                with self.assertRaises(RuntimeError):environment.close()
            self.assertTrue(environment.report['observedTreeStopped']);self.assertFalse(environment.report['emulatorStopped'])
    def test_unknown_avd_is_rejected_without_booting_or_rooting(self):
        device=Mock()
        with self.assertRaises(ValueError):AccountEnvironment(Path('.'),'personal_phone',device,Path('.'))
        self.assertFalse(device.mock_calls)
    def test_product_present_refuses_ca_root_bootstrap(self):
        # Bootstrap must check absence immediately before any root command,
        # independent of an earlier successful boot preflight.
        environment=AccountEnvironment.__new__(AccountEnvironment)
        environment.device=Mock();environment.report={}
        environment.device.require_product_absent.side_effect=RuntimeError('Product present')
        with self.assertRaises(RuntimeError):environment.bootstrap(Mock())
        environment.device.call.assert_called_once_with('shell','am','force-stop','com.xallor.device.tests')
    def test_base_image_drift_rejects_cleanup_even_without_started_emulator(self):
        with tempfile.TemporaryDirectory() as temp:
            output=Path(temp);image=output/'system.img';image.write_bytes(b'changed')
            environment=AccountEnvironment.__new__(AccountEnvironment)
            environment.output=output;environment.stream=None;environment.tree=None;environment.process=None
            environment.report={};environment.before=[dict(path=str(image),sha256='0'*64)]
            with self.assertRaises(RuntimeError):environment.close()
            self.assertFalse(environment.report['sdkImagesUnchanged'])
