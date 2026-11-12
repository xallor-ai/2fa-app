import copy
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from android_layout_proof import verify_layout_case


class LayoutProofTests(unittest.TestCase):
    def fixture(self):
        self.case='360-light-2.0'
        self.report=dict(case=self.case,widthDp=360,fontScale=2,night=False,resourceHeightDp=408,
                         passed=True,proofVersion=3,publicFixtureFreshReset=True,
                         requestedDisplayHeightDp=480,liveBackendLoginVerified=False,
                         observations=[dict(renderedQrDecoded=True),dict(publicSheetSecurityFlagRestored=True)])
        self.images=[f'ui-layout-{self.case}-{p}.png' for p in ['login-password','login-code','register','transfer-qr','transfer-uri']]
    def check(self, report, images=None, log='OK (1 test)', scope='pages', healthy=True):
        return verify_layout_case(log,report,self.images if images is None else images,self.case,480,scope,healthy)
    def test_complete_public_evidence_and_explicit_home_scope(self):
        self.fixture();self.assertTrue(self.check(self.report))
        home=dict(self.report,observations=[])
        self.assertTrue(self.check(home,images=[],scope='home'))
        self.assertFalse(self.check(home,images=[],scope='pages'))
    def test_old_weak_or_wrong_configuration_proof_is_rejected(self):
        self.fixture()
        for key,value in [('proofVersion',2),('publicFixtureFreshReset',False),('requestedDisplayHeightDp',800),
                          ('widthDp',390),('fontScale',1),('night',True),('case','390-dark-1.0'),
                          ('liveBackendLoginVerified',True),('resourceHeightDp',0)]:
            with self.subTest(key=key):self.assertFalse(self.check(dict(self.report,**{key:value})))
        for flag in ['renderedQrDecoded','publicSheetSecurityFlagRestored']:
            r=copy.deepcopy(self.report);r['observations']=[x for x in r['observations'] if flag not in x]
            self.assertFalse(self.check(r))
    def test_missing_artifact_failed_execution_and_unknown_scope_cannot_pass(self):
        self.fixture()
        self.assertFalse(self.check(self.report,images=self.images[:-1]))
        self.assertFalse(self.check(self.report,log='FAILURES!!! OK (1 test)'))
        self.assertFalse(self.check(self.report,log='INSTRUMENTATION_FAILED OK (1 test)'))
        self.assertFalse(self.check(self.report,healthy=False))
        self.assertFalse(self.check(self.report,scope='typo'))
        self.assertFalse(self.check(dict(self.report,issues=['clipped'])))
        self.assertFalse(self.check(dict(self.report,failure='execution failed')))
