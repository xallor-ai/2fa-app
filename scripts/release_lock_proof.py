"""Bounded proof of external UI behavior, not a production-private-data oracle."""
from owned_device_precondition import verify_owned_initial_device
from app_credential_proof import verify_app_credential_surface


def verify_release_lock_proof(p):
    if not verify_owned_initial_device(p.get('initialDevicePrecondition')): return False
    if not verify_app_credential_surface(p.get('appCredentialSurface'), 4, 1, 2): return False
    if type(p.get('proofVersion')) is not int or p['proofVersion'] != 1 or p.get('scenario') != 'release-app-lock':
        return False
    for k in ('passed','enabledThroughUi','protectedEditAndOtpVerified','migrationVisibleBeforeLeave',
              'wrongPinDenied','cancelledReturnStayedLocked','foregroundPinReopened','migrationPreviewCleared',
              'coldBlockedBeforeAuthentication','coldPinAndOtpVerified','cancelledDisableKeptProtection',
              'cancelledDisableKeptUiChecked','cancelDisableColdBlocked','appLock'):
        if p.get(k) is not True: return False
    for k in ('appDebuggable','appBackupAllowed','appCleartextAllowed','privateAppFilesRead',
              'privateVaultFilesRead','productionDebugHooksUsed'):
        if p.get(k) is not False: return False
    uid, app = p.get('driverUid'), p.get('appUid')
    if type(uid) is not int or type(app) is not int or min(uid,app) < 10000 or uid == app: return False
    for k, n in [('systemPinInputs',4),('wrongPinAttempts',1),('cancelledPrompts',2)]:
        if type(p.get(k)) is not int or p[k] != n: return False
    pids = (p.get('firstPid'),p.get('reopenedPid'),p.get('finalPid'))
    return all(isinstance(v,str) and v.isascii() and v.isdigit() and int(v)>0 for v in pids) and len(set(pids))==3
