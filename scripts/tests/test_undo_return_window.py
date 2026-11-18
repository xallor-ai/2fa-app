import importlib.util
from pathlib import Path
import sys
import unittest

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
spec=importlib.util.spec_from_file_location('undo_return_auth',Path(__file__).resolve().parents[1]/'android-auth-tests.py')
auth=importlib.util.module_from_spec(spec);spec.loader.exec_module(auth)


class UndoReturnWindowTests(unittest.TestCase):
    def proof(self,**changes):
        r=dict(passed=True,phase='complete',windowProofVersion=2,systemPins=3,
               guardBoundary="live-app-entry",detachedReplayUsed=False,liveUndoPositive=True,naturalExpiryObserved=True,expiredNoopCompleted=True,
               startedA=1000,lockedA=2000,returnedA=4000,clickBefore=4500,clickAfter=4600,restoredAt=5000,
               startedB=6000,lockedB=7000,returnedB=9000,undoGoneB=16500,naturalFinalB=16550,expiredCallBefore=16600,expiredCallAfter=16601,finalObserved=17000)
        r.update(changes);return r
    def test_valid_ui_undo_and_second_original_expiry(self):
        auth.verify_undo_return_window(self.proof())
    def test_return_or_click_at_original_deadline_is_rejected(self):
        for change in [dict(returnedA=11000,clickBefore=11000,clickAfter=11000),dict(clickAfter=11000),dict(returnedB=16000)]:
            with self.subTest(change=change),self.assertRaises(ValueError):auth.verify_undo_return_window(self.proof(**change))
    def test_reordered_partial_or_legacy_report_is_rejected(self):
        for change in [dict(lockedA=5000),dict(restoredAt=6500),dict(lockedB=5000),dict(expiredCallBefore=15000),dict(systemPins=2),dict(phase='return-and-undo')]:
            with self.subTest(change=change),self.assertRaises(ValueError):auth.verify_undo_return_window(self.proof(**change))
        for name in ['clickAfter','naturalFinalB']:
            r=self.proof();del r[name]
            with self.subTest(name=name),self.assertRaises(ValueError):auth.verify_undo_return_window(r)
    def test_truthy_and_noninteger_fields_do_not_prove_success(self):
        for change in [dict(passed='true'),dict(windowProofVersion=True),dict(clickBefore=True),dict(systemPins='3')]:
            with self.subTest(change=change),self.assertRaises(ValueError):auth.verify_undo_return_window(self.proof(**change))
    def test_ui_expiry_must_be_natural_and_within_observation_budget(self):
        for change in [dict(undoGoneB=15999),dict(naturalFinalB=16650),dict(undoGoneB=19000,naturalFinalB=19000,expiredCallBefore=19001,expiredCallAfter=19002,finalObserved=19003)]:
            with self.subTest(change=change),self.assertRaises(ValueError):auth.verify_undo_return_window(self.proof(**change))


    def test_new_boundary_contract_rejects_legacy_and_missing_completion(self):
        for key in ['guardBoundary','detachedReplayUsed','liveUndoPositive','naturalExpiryObserved','expiredNoopCompleted']:
            data=self.proof();del data[key]
            with self.subTest(missing=key),self.assertRaises(ValueError):auth.verify_undo_return_window(data)
        for change in [dict(windowProofVersion=1),dict(guardBoundary='detached-ui'),dict(detachedReplayUsed=True),dict(detachedReplayUsed=0),dict(liveUndoPositive=1),dict(naturalExpiryObserved=False),dict(expiredNoopCompleted=False)]:
            with self.subTest(change=change),self.assertRaises(ValueError):auth.verify_undo_return_window(self.proof(**change))

if __name__=='__main__':unittest.main()
