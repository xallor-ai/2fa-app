import sys
from pathlib import Path
import unittest
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from release_proof import verify_release_proof


class ReleaseProofTests(unittest.TestCase):
    def fixture(self):
        p=dict(proofVersion=2,driverUid=10132,appUid=10133,firstPid='200',reopenedPid='201',transferReadMillis=1500)
        for k in ['passed','initialQrFullSize','uriCopiedToIndependentUid','originalLabelPreserved','pngCopiedToIndependentUid','pngDecodesToCopiedUri','pngReadOnly','clipboardGrantReadVerified','receiverClipboardCleared','coldRestoreVerified','deleteUndoVerified','addedAndOtpVerified','editedAliasVerified']:p[k]=True
        for k in ['appDebuggable','privateAppFilesRead','privateVaultFilesRead','productionDebugHooksUsed','appLock']:p[k]=False
        return p
    def test_complete_independent_uid_and_actual_transfer(self):
        self.assertTrue(verify_release_proof(self.fixture()))
    def test_missing_transfer_or_unsafe_scope_cannot_inherit_old_smoke(self):
        p=self.fixture()
        for k in ['initialQrFullSize','uriCopiedToIndependentUid','pngDecodesToCopiedUri','receiverClipboardCleared','clipboardGrantReadVerified']:
            q=dict(p);q.pop(k);self.assertFalse(verify_release_proof(q))
        for k in ['appDebuggable','privateVaultFilesRead','productionDebugHooksUsed','appLock']:
            self.assertFalse(verify_release_proof(dict(p,**{k:True})))
        self.assertFalse(verify_release_proof(dict(p,proofVersion=1)))
    def test_same_identity_no_process_restart_or_expired_read_is_rejected(self):
        p=self.fixture()
        self.assertFalse(verify_release_proof(dict(p,appUid=p['driverUid'])))
        self.assertFalse(verify_release_proof(dict(p,driverUid=2000)))
        self.assertFalse(verify_release_proof(dict(p,driverUid=True)))
        self.assertFalse(verify_release_proof(dict(p,reopenedPid=p['firstPid'])))
        self.assertFalse(verify_release_proof(dict(p,transferReadMillis=30_000)))
        self.assertFalse(verify_release_proof(dict(p,transferReadMillis=False)))
