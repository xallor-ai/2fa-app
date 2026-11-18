"""Ownership-gated initial device readiness; separate from application authentication."""

OWNED_INITIAL_MARKER = 'new-public-emulator-pin'


def owned_initial_credential_args(lease):
    if lease is None:
        return []
    if getattr(lease, 'owned', None) is not True:
        raise RuntimeError('Initial credential UI requires the newly owned test PIN')
    return ['-e', 'ownedInitialCredential', OWNED_INITIAL_MARKER]


def verify_owned_initial_device(p):
    if not isinstance(p, dict) or type(p.get('proofVersion')) is not int or p['proofVersion'] != 1:
        return False
    if 'failureType' in p or 'finalStateObservationFailureType' in p:
        return False
    if p.get('boundary') != 'before-initial-app-launch' or any(p.get(k) is not True for k in
            ('ownershipMarkerAccepted', 'emulatorGuard', 'initialOnly', 'passed')):
        return False
    states = [p.get(k) for k in ('before', 'afterWake', 'afterReveal', 'final')]
    if any(not isinstance(s, dict) or any(type(s.get(k)) is not bool for k in
            ('interactive', 'deviceSecure', 'deviceLocked', 'keyguardShowing')) for s in states):
        return False
    before, awake, revealed, final = states
    if any(s['deviceSecure'] is not True for s in states) or awake['interactive'] is not True:
        return False
    if not final['interactive'] or final['deviceLocked'] or final['keyguardShowing']:
        return False
    start, end = p.get('startedElapsed'), p.get('finishedElapsed')
    if type(start) is not int or type(end) is not int or not 0 <= start <= end <= start + 20000:
        return False
    for key in ('wakeCalls', 'swipeCalls', 'devicePinInputs', 'pinSelectorMatches'):
        if type(p.get(key)) is not int or p[key] not in (0, 1):
            return False
    if p['wakeCalls'] != int(not before['interactive']):
        return False
    if type(p.get('pinEntryInitiallyVisible')) is not bool or type(p.get('challengeObserved')) is not bool:
        return False
    if p['swipeCalls'] and (p['pinEntryInitiallyVisible'] or not awake['keyguardShowing']):
        return False
    challenge = any(s['deviceLocked'] for s in states[:3]) or p['pinEntryInitiallyVisible'] or p['pinSelectorMatches'] == 1
    if p['challengeObserved'] != challenge or p['devicePinInputs'] != int(challenge) or 'pinEntryResource' not in p:
        return False
    if challenge:
        return (p['pinSelectorMatches'] == 1 and p.get('pinEntryResource') == 'com.android.systemui:id/pinEntry'
                and revealed['deviceLocked'] and revealed['keyguardShowing'])
    return p['pinSelectorMatches'] == 0 and p.get('pinEntryResource') is None
