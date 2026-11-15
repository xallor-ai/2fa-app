from pathlib import Path
import sys,unittest
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from release_account_cancel import validate_cancel_proof

class CancelProofTest(unittest.TestCase):
    def test_identity_switch_needs_commit_before_release_and_cold_identity(self):
        p=dict(passed=True,caseId='a'*32,mode='switch',driverUid=10100,appUid=10101,firstPid='200',secondPid='201',
            appDebuggable=False,productPrivateFilesRead=False,productionDebugHooksUsed=False,credentialsRecorded=False,
            freshLocalTokensEmpty=True,heldUpstreamAcknowledged=True,actionCompletedBeforeRelease=True,releaseAcknowledged=True,coldStateVerified=True,
            newIdentityCommittedBeforeRelease=True,newIdentityDataAndOtpBeforeRelease=True,postReleaseStateStable=True,newIdentityColdPersisted=True)
        validate_cancel_proof(p,'a'*32,'switch','OK (1 test)')
        for change in ({'newIdentityCommittedBeforeRelease':False},{'newIdentityDataAndOtpBeforeRelease':False},{'postReleaseStateStable':'true'},{'secondPid':'200'},{'appUid':10100}):
            with self.subTest(change=change),self.assertRaises(ValueError):validate_cancel_proof(p|change,'a'*32,'switch','OK (1 test)')
    def test_lock_case_cannot_pass_with_only_shell_or_ui_presence_flags(self):
        with self.assertRaises(ValueError):validate_cancel_proof(dict(passed=True,caseId='a'*32,mode='home-locked'),'a'*32,'home-locked','OK (1 test)')
