from pathlib import Path
import sys,tempfile,unittest,json
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from release_account_runner import finish_report,validate_account_proof,verified_file

class ReleaseAccountRunnerTest(unittest.TestCase):
    def test_failed_cleanup_cannot_produce_success_exit(self):
        with tempfile.TemporaryDirectory() as temp:
            output=Path(temp)
            self.assertEqual(1,finish_report({'passed':False,'cleanupErrors':['emulator:RuntimeError']},output))
            self.assertFalse(json.loads((output/'report.json').read_text())['passed'])
    def test_truthy_fields_and_same_pid_are_not_native_success(self):
        good={key:True for key in ('passed','registeredWithActualSmtp','defaultSyncEnabled','realCloudRowReadBack','coldAccountAndOtpPersisted','passwordLoginAndSyncVerified')}
        good.update(productPrivateFilesRead=False,appDebuggable=False,productionDebugHooksUsed=False,credentialsRecorded=False,firstPid=100,secondPid=101)
        validate_account_proof(good,1,'OK (1 test)')
        for changes in ({'passed':'true'},{'appDebuggable':0},{'secondPid':100},{'firstPid':True}):
            with self.subTest(changes=changes),self.assertRaises(ValueError):validate_account_proof(good|changes,1,'OK (1 test)')
        for count,text in ((0,'OK (1 test)'),(1,'FAILURES!!! OK (1 test)')):
            with self.assertRaises(ValueError):validate_account_proof(good,count,text)
    def test_artifact_digest_mismatch_is_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/'app.apk';path.write_bytes(b'not-the-approved-apk')
            with self.assertRaises(ValueError):verified_file(path,'0'*64)
