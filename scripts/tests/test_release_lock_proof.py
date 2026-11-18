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
        p['initialDevicePrecondition'] = dict(proofVersion=1,boundary='before-initial-app-launch',ownershipMarkerAccepted=True,emulatorGuard=True,initialOnly=True,passed=True,
            startedElapsed=1000,finishedElapsed=2000,wakeCalls=1,swipeCalls=1,devicePinInputs=1,pinEntryInitiallyVisible=False,challengeObserved=True,pinSelectorMatches=1,
            pinEntryResource="com.android.systemui:id/pinEntry",
            before=dict(interactive=False,deviceSecure=True,deviceLocked=True,keyguardShowing=True),
            afterWake=dict(interactive=True,deviceSecure=True,deviceLocked=True,keyguardShowing=True),
            afterReveal=dict(interactive=True,deviceSecure=True,deviceLocked=True,keyguardShowing=True),
            final=dict(interactive=True,deviceSecure=True,deviceLocked=False,keyguardShowing=False))
        events=[]
        for action,count in [('correct-pin',4),('wrong-pin',1),('cancel',2)]:
            for _ in range(count):
                event=dict(mode='legacy-edittext',action=action,systemPackageBound=True,legacyEditorCount=1)
                if action=='cancel':event.update(controlActions=1,surfaceGone=True)
                else:
                    event.update(inputActions=1,enterActions=1)
                    if action=='correct-pin':event['surfaceGone']=True
                    else:event.update(wrongErrorObserved=True,surfaceStillVisible=True)
                events.append(event)
        p['appCredentialSurface']=dict(proofVersion=1,events=events)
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

    def test_missing_owned_initial_device_proof_cannot_inherit_success(self):
        p=self.fixture();p.pop('initialDevicePrecondition')
        self.assertFalse(verify_release_lock_proof(p))

    def test_missing_app_credential_surface_observations_are_rejected(self):
        p=self.fixture();p.pop('appCredentialSurface')
        self.assertFalse(verify_release_lock_proof(p))
