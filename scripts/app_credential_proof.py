"""Validate observed App authentication actions, not a second UI detector."""
from collections import Counter


def verify_app_credential_surface(p, correct_pins, wrong_pins, cancels):
    if not isinstance(p, dict) or type(p.get('proofVersion')) is not int or p['proofVersion'] != 1:
        return False
    events = p.get('events')
    if not isinstance(events, list) or len(events) != correct_pins + wrong_pins + cancels:
        return False
    counts = Counter()
    for e in events:
        if not isinstance(e, dict) or 'failureType' in e or e.get('systemPackageBound') is not True:
            return False
        mode, action = e.get('mode'), e.get('action')
        if mode == 'systemui-numeric':
            if any(e.get(k) is not True for k in ('appIdentityBound', 'completeNumericPad')): return False
        elif mode == 'legacy-edittext':
            if type(e.get('legacyEditorCount')) is not int or e['legacyEditorCount'] != 1: return False
        else: return False
        if action == 'cancel':
            if 'inputActions' in e or 'enterActions' in e: return False
            if 'surfaceStillVisible' in e and e['surfaceStillVisible'] is not False: return False
            n = e.get('controlActions')
            if type(n) is not int or n not in ((1,) if mode == 'systemui-numeric' else (1, 2, 3)) or e.get('surfaceGone') is not True:
                return False
        elif action in ('correct-pin', 'wrong-pin'):
            n = 6 if mode == 'systemui-numeric' else 1
            if type(e.get('inputActions')) is not int or e['inputActions'] != n or type(e.get('enterActions')) is not int or e['enterActions'] != 1:
                return False
            if action == 'correct-pin' and (e.get('surfaceGone') is not True or ('surfaceStillVisible' in e and e['surfaceStillVisible'] is not False)): return False
            if action == 'wrong-pin' and (e.get('wrongErrorObserved') is not True or e.get('surfaceStillVisible') is not True or ('surfaceGone' in e and e['surfaceGone'] is not False)): return False
        else: return False
        counts[action] += 1
    return counts == Counter({'correct-pin': correct_pins, 'wrong-pin': wrong_pins, 'cancel': cancels})
