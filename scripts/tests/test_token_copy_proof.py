import importlib.util
from pathlib import Path
import sys
import unittest
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
spec=importlib.util.spec_from_file_location('token_copy_driver',Path(__file__).resolve().parents[1]/'android-device-tests.py')
driver=importlib.util.module_from_spec(spec);spec.loader.exec_module(driver)

class TokenCopyProofTests(unittest.TestCase):
    def proof(self,**changes):
        data=dict(passed=True,copyProofVersion=2,guardBoundary='live-app-entry',detachedReplayUsed=False,
                  ordinaryUiClick=True,staleRenderBoundary=True,realWallClock=True,liveCopyPositive=True,
                  deletedCopyDenied=True,restoredCopyPositive=True,deletedEntryGuardPreservedClipboard=True,
                  undoAfterCopies=True,applicationLock=False,boundaryStartMillis=30001,boundaryEndMillis=30006,
                  publicOldCode='755224',publicCopiedCode='287082')
        data.update(changes);return data
    def test_current_live_boundary_is_accepted(self):driver.verify_token_copy_proof(self.proof())
    def test_legacy_partial_or_forged_boundary_is_rejected(self):
        for key in self.proof():
            data=self.proof();del data[key]
            with self.subTest(missing=key),self.assertRaises(ValueError):driver.verify_token_copy_proof(data)
        for key,value in self.proof().items():
            if type(value) is bool:
                for bad in [not value,int(value)]:
                    with self.subTest(key=key,bad=bad),self.assertRaises(ValueError):driver.verify_token_copy_proof(self.proof(**{key:bad}))
        for change in [dict(copyProofVersion=1),dict(copyProofVersion=True),dict(passed=1),dict(guardBoundary='detached-ui'),dict(detachedReplayUsed=True),dict(detachedReplayUsed=0),dict(liveCopyPositive=1),dict(deletedCopyDenied=False),dict(restoredCopyPositive=False),dict(applicationLock=True)]:
            with self.subTest(change=change),self.assertRaises(ValueError):driver.verify_token_copy_proof(self.proof(**change))
    def test_original_real_activation_window_must_be_ordered_and_under_one_period(self):
        for change in [dict(boundaryStartMillis=True),dict(boundaryStartMillis=-1),dict(boundaryEndMillis=30000),dict(boundaryEndMillis=60001)]:
            with self.subTest(change=change),self.assertRaises(ValueError):driver.verify_token_copy_proof(self.proof(**change))

    def test_copied_code_must_be_fresh_for_public_fixture_actual_window(self):
        for change in [dict(publicCopiedCode='755224'),dict(publicCopiedCode='000000'),dict(publicCopiedCode=287082),dict(publicOldCode='287082'),dict(publicOldCode='not-code')]:
            with self.subTest(change=change),self.assertRaises(ValueError):driver.verify_token_copy_proof(self.proof(**change))

if __name__=='__main__':unittest.main()
