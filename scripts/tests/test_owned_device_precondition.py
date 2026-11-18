from pathlib import Path
import copy
import sys
import unittest
from types import SimpleNamespace
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from owned_device_precondition import owned_initial_credential_args,verify_owned_initial_device

class OwnedInitialDeviceTests(unittest.TestCase):
    def proof(self):return dict(proofVersion=1,boundary='before-initial-app-launch',ownershipMarkerAccepted=True,emulatorGuard=True,initialOnly=True,passed=True,
            startedElapsed=1000,finishedElapsed=2000,wakeCalls=1,swipeCalls=1,devicePinInputs=1,pinEntryInitiallyVisible=False,challengeObserved=True,pinSelectorMatches=1,
            pinEntryResource="com.android.systemui:id/pinEntry",
            before=dict(interactive=False,deviceSecure=True,deviceLocked=True,keyguardShowing=True),
            afterWake=dict(interactive=True,deviceSecure=True,deviceLocked=True,keyguardShowing=True),
            afterReveal=dict(interactive=True,deviceSecure=True,deviceLocked=True,keyguardShowing=True),
            final=dict(interactive=True,deviceSecure=True,deviceLocked=False,keyguardShowing=False))
    def test_new_owned_credential_is_the_only_host_marker_source(self):
        self.assertEqual([],owned_initial_credential_args(None))
        self.assertEqual(['-e','ownedInitialCredential','new-public-emulator-pin'],owned_initial_credential_args(SimpleNamespace(owned=True)))
        for bad in [False,None,1,'true']:
            with self.subTest(bad=bad),self.assertRaises(RuntimeError):owned_initial_credential_args(SimpleNamespace(owned=bad))
    def test_actual_credential_challenge_and_already_unlocked_are_accepted(self):
        self.assertTrue(verify_owned_initial_device(self.proof()))
        p=self.proof();p.update(wakeCalls=0,swipeCalls=0,devicePinInputs=0,challengeObserved=False,pinSelectorMatches=0,pinEntryResource=None)
        for k in ['before','afterWake','afterReveal']:p[k]=dict(p['final'])
        self.assertTrue(verify_owned_initial_device(p))
        p=self.proof();p.update(swipeCalls=0,pinEntryInitiallyVisible=True)
        self.assertTrue(verify_owned_initial_device(p))
    def test_missing_boolean_truthy_old_or_incomplete_proofs_are_rejected(self):
        for key in self.proof():
            p=self.proof();p.pop(key)
            with self.subTest(missing=key):self.assertFalse(verify_owned_initial_device(p))
        for key in ['ownershipMarkerAccepted','emulatorGuard','initialOnly','passed']:
            for bad in [False,1,'true']:
                p=self.proof();p[key]=bad
                with self.subTest(key=key,bad=bad):self.assertFalse(verify_owned_initial_device(p))
        for key in ['before','afterWake','afterReveal','final']:
            for flag in ['interactive','deviceSecure','deviceLocked','keyguardShowing']:
                p=self.proof();p[key][flag]=1
                with self.subTest(key=key,flag=flag):self.assertFalse(verify_owned_initial_device(p))
    def test_challenge_requires_exactly_one_real_pin_and_finished_unlock(self):
        for changes in [dict(devicePinInputs=0),dict(devicePinInputs=2),dict(devicePinInputs=True),dict(challengeObserved=False),dict(swipeCalls=2),dict(wakeCalls=0),dict(pinEntryInitiallyVisible=True),dict(finishedElapsed=21001),dict(finishedElapsed=999),dict(proofVersion=True),dict(boundary='every-start')]:
            p=self.proof();p.update(changes)
            with self.subTest(changes=changes):self.assertFalse(verify_owned_initial_device(p))
        for changes in [dict(deviceLocked=True),dict(keyguardShowing=True),dict(interactive=False),dict(deviceSecure=False)]:
            p=self.proof();p['final'].update(changes)
            with self.subTest(final=changes):self.assertFalse(verify_owned_initial_device(p))
    def test_observation_failure_cannot_be_relabelled_passed(self):
        for key in ['failureType','finalStateObservationFailureType']:
            p=self.proof();p[key]='ControlledObservationError'
            with self.subTest(key=key):self.assertFalse(verify_owned_initial_device(p))

if __name__=='__main__':unittest.main()
