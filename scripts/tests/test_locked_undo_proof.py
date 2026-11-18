import importlib.util
from pathlib import Path
import sys
import unittest

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
spec=importlib.util.spec_from_file_location('locked_undo_auth',Path(__file__).resolve().parents[1]/'android-auth-tests.py')
auth=importlib.util.module_from_spec(spec)
spec.loader.exec_module(auth)


class LockedUndoProofTests(unittest.TestCase):
    def proof(self, **changes):
        data=dict(passed=True,phase='complete',windowProofVersion=2,systemPins=2,originalStartedElapsed=1000,
                  guardBoundary="live-app-entry",detachedReplayUsed=False,liveCopyPositive=True,lockedCopyDenied=True,lockedUndoDenied=True,expiredNoopCompleted=True,
                  lockedCallbacksStartedElapsed=1500,lockedCallbacksEndedElapsed=1600,observedAfterDeadlineElapsed=11100)
        data.update(changes)
        return data

    def test_actual_callback_window_and_later_expiry_are_accepted(self):
        auth.verify_locked_undo_window(self.proof())

    def test_legacy_success_without_callback_measurements_is_rejected(self):
        for missing in ['windowProofVersion','lockedCallbacksStartedElapsed','lockedCallbacksEndedElapsed']:
            data=self.proof();del data[missing]
            with self.subTest(missing=missing),self.assertRaises(ValueError):auth.verify_locked_undo_window(data)

    def test_delayed_or_crossing_callback_cannot_claim_lock_rejection(self):
        for changes in [dict(lockedCallbacksStartedElapsed=11000,lockedCallbacksEndedElapsed=11001),dict(lockedCallbacksEndedElapsed=11000)]:
            with self.subTest(changes=changes),self.assertRaises(ValueError):auth.verify_locked_undo_window(self.proof(**changes))

    def test_reversed_unexpired_or_noninteger_measurements_are_rejected(self):
        for changes in [dict(lockedCallbacksEndedElapsed=1400),dict(lockedCallbacksStartedElapsed=999),dict(observedAfterDeadlineElapsed=10999),dict(originalStartedElapsed=-1),dict(systemPins=True)]:
            with self.subTest(changes=changes),self.assertRaises(ValueError):auth.verify_locked_undo_window(self.proof(**changes))

    def test_partial_failure_or_truthy_version_is_rejected(self):
        for changes in [dict(passed=False),dict(passed='true'),dict(phase='locked'),dict(systemPins=1),dict(windowProofVersion=True)]:
            with self.subTest(changes=changes),self.assertRaises(ValueError):auth.verify_locked_undo_window(self.proof(**changes))


    def test_new_boundary_contract_cannot_reuse_legacy_or_partial_success(self):
        for key in ['guardBoundary','detachedReplayUsed','liveCopyPositive','lockedCopyDenied','lockedUndoDenied','expiredNoopCompleted']:
            data=self.proof();del data[key]
            with self.subTest(missing=key),self.assertRaises(ValueError):auth.verify_locked_undo_window(data)
        for change in [dict(windowProofVersion=1),dict(guardBoundary='detached-ui'),dict(detachedReplayUsed=True),dict(detachedReplayUsed=0),dict(liveCopyPositive=1),dict(lockedCopyDenied=False),dict(lockedUndoDenied=False),dict(expiredNoopCompleted=False)]:
            with self.subTest(change=change),self.assertRaises(ValueError):auth.verify_locked_undo_window(self.proof(**change))

if __name__=='__main__':unittest.main()
