from pathlib import Path
import sys,unittest,tempfile,json
from unittest.mock import Mock
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from android_launch_diagnostics import summarize_system,collect_launch_failure

class LaunchDiagnosticsTest(unittest.TestCase):
    def test_only_allowlisted_metadata_survives_untrusted_system_output(self):
        source=dict(boot='1\n',uptime='125.50 70.25\n',memory='MemTotal: 2000000 kB\nMemAvailable: 100000 kB\nPassword: private-value\n',
            processes='PID PPID S RSS NAME\n2311 89 S 120000 com.xallor.app\n2312 89 S 120000 unrelated-private-value\n',
            activities='mResumedActivity: ActivityRecord{abc u0 com.xallor.app/.MainActivity t2}\nintent extras private-value',load='1.2 2.3 3.4 2/300 123')
        proof=summarize_system(source)
        self.assertTrue(proof['productResumedAtObservation']);self.assertEqual(2311,proof['productProcesses'][0]['pid'])
        self.assertEqual(100000,proof['memoryKiB']['MemAvailable'])
        self.assertNotIn('private-value',json.dumps(proof));self.assertNotIn('extras',json.dumps(proof))
    def test_partial_diagnostic_failures_do_not_hide_primary_native_failure(self):
        device=Mock();device.call.side_effect=RuntimeError('credential-must-not-be-logged')
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/'diagnostics.json';collect_launch_failure(device,path)
            proof=json.loads(path.read_text());self.assertTrue(proof['errors'])
            self.assertFalse(proof['changesAcceptanceResult']);self.assertNotIn('credential-must-not-be-logged',path.read_text())
