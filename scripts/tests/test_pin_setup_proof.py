from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from pin_setup_proof import verify_pin_setup


class PinSetupProofTests(unittest.TestCase):
    def fixture(self):
        p = dict(proofVersion=1, systemPins=4, expectedCanonicalSha256='a'*64, pid=100)
        for k in ('passed', 'emptyOriginalSystemCredential', 'pinCreatedThroughSettings',
                  'sameRecoveryActivity', 'realKeyguardRechecked', 'previewClearedOnSettings',
                  'noAllocationBeforeConfirm', 'oldCiphertextPreserved', 'appLockPreserved',
                  'systemPicker', 'newProtectionAuthenticated', 'newActivityReadSelectedVault',
                  'fullCanonicalVerified', 'fixtureDocumentRemoved'):
            p[k] = True
        r = dict(passed=True, fullCanonicalVerified=True, oldCiphertextPreserved=True,
                 pid=101, previousPid=100, systemPins=2)
        return p, r

    def test_actual_complete_scenario(self):
        self.assertTrue(verify_pin_setup(*self.fixture()))

    def test_opening_settings_without_ui_pin_or_return_is_insufficient(self):
        for k in ('pinCreatedThroughSettings', 'sameRecoveryActivity', 'realKeyguardRechecked',
                  'previewClearedOnSettings', 'noAllocationBeforeConfirm', 'fixtureDocumentRemoved'):
            p, r = self.fixture(); p[k] = False
            with self.assertRaises(ValueError): verify_pin_setup(p, r)

    def test_ui_only_or_same_process_cannot_prove_persisted_recovery(self):
        p, r = self.fixture(); r['fullCanonicalVerified'] = False
        with self.assertRaises(ValueError): verify_pin_setup(p, r)
        p, r = self.fixture(); r['pid'] = p['pid']
        with self.assertRaises(ValueError): verify_pin_setup(p, r)
        p, r = self.fixture(); p['systemPins'] = True
        with self.assertRaises(ValueError): verify_pin_setup(p, r)
