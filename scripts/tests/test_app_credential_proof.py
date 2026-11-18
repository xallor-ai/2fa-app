import copy
from pathlib import Path
import sys
import unittest
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from app_credential_proof import verify_app_credential_surface

class AppCredentialProofTests(unittest.TestCase):
    def proof(self,mode='systemui-numeric'):
        events=[]
        for action in ['correct-pin']*4+['wrong-pin']+['cancel']*2:
            e=dict(mode=mode,action=action,systemPackageBound=True)
            if mode=='systemui-numeric':e.update(appIdentityBound=True,completeNumericPad=True)
            else:e['legacyEditorCount']=1
            if action=='cancel':e.update(controlActions=1,surfaceGone=True)
            else:
                e.update(inputActions=6 if mode=='systemui-numeric' else 1,enterActions=1)
                if action=='correct-pin':e['surfaceGone']=True
                else:e.update(wrongErrorObserved=True,surfaceStillVisible=True)
            events.append(e)
        return dict(proofVersion=1,events=events)
    def test_actual_modes_and_original_action_counts_are_accepted(self):
        for mode in ['legacy-edittext','systemui-numeric']:
            self.assertTrue(verify_app_credential_surface(self.proof(mode),4,1,2))
    def test_missing_identity_or_boolean_truthiness_never_admits_new_mode(self):
        for key in ['systemPackageBound','appIdentityBound','completeNumericPad']:
            for bad in [None,False,1,'true']:
                p=self.proof();p['events'][0][key]=bad
                with self.subTest(key=key,bad=bad):self.assertFalse(verify_app_credential_surface(p,4,1,2))
    def test_missing_editor_or_incomplete_numeric_controls_are_rejected(self):
        for mode in ['legacy-edittext','systemui-numeric']:
            for changes in [dict(inputActions=0),dict(inputActions=True),dict(enterActions=0),dict(mode='unknown'),dict(failureType='Controlled')]:
                p=self.proof(mode);p['events'][0].update(changes)
                with self.subTest(mode=mode,changes=changes):self.assertFalse(verify_app_credential_surface(p,4,1,2))
    def test_absent_edittext_alone_cannot_prove_wrong_pin_or_cancellation(self):
        for index,key in [(0,'surfaceGone'),(4,'wrongErrorObserved'),(4,'surfaceStillVisible'),(5,'surfaceGone')]:
            p=self.proof();p['events'][index].pop(key)
            with self.subTest(index=index,key=key):self.assertFalse(verify_app_credential_surface(p,4,1,2))
        for change in [dict(controlActions=0),dict(controlActions=2),dict(surfaceGone=1)]:
            p=self.proof();p['events'][5].update(change)
            with self.subTest(change=change):self.assertFalse(verify_app_credential_surface(p,4,1,2))
        p=self.proof();p['events'].pop();self.assertFalse(verify_app_credential_surface(p,4,1,2))
    def test_contradictory_visibility_or_pin_submission_cannot_count_as_cancel(self):
        for index,changes in [(4,dict(surfaceGone=True)),(0,dict(surfaceStillVisible=True)),(5,dict(inputActions=6)),(5,dict(enterActions=1))]:
            p=self.proof();p['events'][index].update(changes)
            with self.subTest(index=index,changes=changes):self.assertFalse(verify_app_credential_surface(p,4,1,2))
    def test_optional_visibility_counterpart_must_be_literal_false(self):
        for index,key in [(0,'surfaceStillVisible'),(4,'surfaceGone'),(5,'surfaceStillVisible')]:
            p=self.proof();p['events'][index][key]=False
            with self.subTest(index=index,key=key,valid=False):self.assertTrue(verify_app_credential_surface(p,4,1,2))
            for bad in [True,1,0,'true','false',None]:
                p=self.proof();p['events'][index][key]=bad
                with self.subTest(index=index,key=key,bad=bad):self.assertFalse(verify_app_credential_surface(p,4,1,2))

if __name__=='__main__':unittest.main()
