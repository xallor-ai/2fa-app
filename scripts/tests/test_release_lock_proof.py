from pathlib import Path
import sys
import unittest

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from release_lock_proof import verify_release_lock_proof


class ReleaseLockProofTests(unittest.TestCase):
    def fixture(self):
        p=dict(proofVersion=1,scenario='release-app-lock',driverUid=10100,appUid=10101,
               firstPid='200',reopenedPid='201',finalPid='202',systemPinInputs=4,wrongPinAttempts=1,cancelledPrompts=2)
        for k in ('passed','enabledThroughUi','protectedEditAndOtpVerified','migrationVisibleBeforeLeave',
                  'wrongPinDenied','cancelledReturnStayedLocked','foregroundPinReopened','migrationPreviewCleared',
                  'coldBlockedBeforeAuthentication','coldPinAndOtpVerified','cancelledDisableKeptProtection',
                  'cancelledDisableKeptUiChecked','cancelDisableColdBlocked','appLock'):
            p[k]=True
        for k in ('appDebuggable','appBackupAllowed','appCleartextAllowed','privateAppFilesRead',
                  'privateVaultFilesRead','productionDebugHooksUsed'): p[k]=False
        return p

    def test_complete_external_uid_protected_flow(self):
        self.assertTrue(verify_release_lock_proof(self.fixture()))

    def test_old_off_smoke_or_missing_negative_checks_cannot_count(self):
        for k in ('enabledThroughUi','wrongPinDenied','cancelledReturnStayedLocked',
                  'coldBlockedBeforeAuthentication','cancelledDisableKeptProtection','migrationPreviewCleared'):
            p=self.fixture();p.pop(k)
            self.assertFalse(verify_release_lock_proof(p))
        self.assertFalse(verify_release_lock_proof(dict(self.fixture(),appLock=False)))

    def test_debug_private_access_or_same_identity_is_rejected(self):
        for k in ('appDebuggable','privateAppFilesRead','productionDebugHooksUsed'):
            self.assertFalse(verify_release_lock_proof(dict(self.fixture(),**{k:True})))
        self.assertFalse(verify_release_lock_proof(dict(self.fixture(),appUid=10100)))
        self.assertFalse(verify_release_lock_proof(dict(self.fixture(),driverUid=2000)))

    def test_no_actual_restart_or_bad_measurements_are_rejected(self):
        self.assertFalse(verify_release_lock_proof(dict(self.fixture(),reopenedPid='200')))
        self.assertFalse(verify_release_lock_proof(dict(self.fixture(),firstPid='')))
        self.assertFalse(verify_release_lock_proof(dict(self.fixture(),wrongPinAttempts=True)))
        self.assertFalse(verify_release_lock_proof(dict(self.fixture(),systemPinInputs=2)))

    def test_ui_only_cancelled_disable_cannot_prove_persistent_protection(self):
        p=self.fixture();p.pop('cancelDisableColdBlocked')
        self.assertFalse(verify_release_lock_proof(p))
        self.assertFalse(verify_release_lock_proof(dict(self.fixture(),finalPid='201')))
        self.assertFalse(verify_release_lock_proof(dict(self.fixture(),systemPinInputs=3)))
