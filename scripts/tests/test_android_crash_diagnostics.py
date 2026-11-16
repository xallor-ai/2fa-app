from pathlib import Path
import sys,json,unittest
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from android_crash_diagnostics import summarize_crash

class CrashDiagnosticsTest(unittest.TestCase):
    def test_filters_to_driver_exception_and_class_names(self):
        raw='''FATAL EXCEPTION: main\nProcess: com.xallor.device.tests, PID: 1234\njava.lang.IllegalStateException: secret-email private\n\tat com.xallor.device.tests.ReleaseCloudManagementTest.foo(ReleaseCloudManagementTest.kt:10)\n\tat android.os.Looper.loop(Looper.java:1)\nCaused by: java.lang.OutOfMemoryError: private-body\n'''
        proof=summarize_crash(raw)
        self.assertEqual('java.lang.IllegalStateException',proof['exceptionType'])
        self.assertEqual('ReleaseCloudManagementTest.foo',proof['topDriverFrame'])
        self.assertNotIn('secret-email',json.dumps(proof));self.assertNotIn('private-body',json.dumps(proof))
        self.assertEqual(['java.lang.OutOfMemoryError'],proof['causeTypes'])
    def test_unrelated_or_unstructured_buffer_is_not_claimed_as_driver_root_cause(self):
        for raw in ('FATAL EXCEPTION: main\nProcess: com.other.app, PID: 1\njava.lang.AssertionError: x\n','not a crash buffer'):
            proof=summarize_crash(raw);self.assertFalse(proof['driverProcess']);self.assertIsNone(proof['exceptionType'])
