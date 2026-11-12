"""Bounded acceptance of Settings-created PIN returning to an existing recovery."""
import re


def verify_pin_setup(p, resumed):
    fields = ('passed', 'emptyOriginalSystemCredential', 'pinCreatedThroughSettings',
              'sameRecoveryActivity', 'realKeyguardRechecked', 'previewClearedOnSettings',
              'noAllocationBeforeConfirm', 'oldCiphertextPreserved', 'appLockPreserved',
              'systemPicker', 'newProtectionAuthenticated', 'newActivityReadSelectedVault',
              'fullCanonicalVerified', 'fixtureDocumentRemoved')
    if any(p.get(k) is not True for k in fields) or type(p.get('proofVersion')) is not int or p['proofVersion'] != 1:
        raise ValueError('Missing full PIN setup recovery evidence')
    if type(p.get('systemPins')) is not int or p['systemPins'] != 4:
        raise ValueError('Expected four real per-use authentications after PIN creation')
    if not isinstance(p.get('expectedCanonicalSha256'), str) or not re.fullmatch('[a-f0-9]{64}', p['expectedCanonicalSha256']):
        raise ValueError('Missing canonical persisted-vault digest')
    if any(resumed.get(k) is not True for k in ('passed', 'fullCanonicalVerified', 'oldCiphertextPreserved')):
        raise ValueError('New process did not verify complete persisted data')
    if type(resumed.get('systemPins')) is not int or resumed['systemPins'] != 2:
        raise ValueError('New process did not authenticate twice')
    values = (p.get('pid'), resumed.get('pid'), resumed.get('previousPid'))
    if any(type(v) is not int or v <= 0 for v in values) or values[0] != values[2] or values[0] == values[1]:
        raise ValueError('Expected a distinct real Android process')
    return True
