"""Check the native public release/clipboard proof; does not run any device tests."""


def verify_release_proof(p):
    required = ('passed','initialQrFullSize','uriCopiedToIndependentUid','originalLabelPreserved',
                'pngCopiedToIndependentUid','pngDecodesToCopiedUri','pngReadOnly','clipboardGrantReadVerified',
                'receiverClipboardCleared','coldRestoreVerified','deleteUndoVerified',
                'addedAndOtpVerified','editedAliasVerified')
    if p.get('proofVersion') != 2 or not all(p.get(k) is True for k in required):
        return False
    if any(p.get(k) is not False for k in ('appDebuggable','privateAppFilesRead','privateVaultFilesRead','productionDebugHooksUsed','appLock')):
        return False
    uid, app = p.get('driverUid'), p.get('appUid')
    if type(uid) is not int or type(app) is not int or uid < 10000 or app < 10000 or uid == app:
        return False
    first, cold = p.get('firstPid',''), p.get('reopenedPid','')
    if not isinstance(first,str) or not isinstance(cold,str) or not first.isascii() or not cold.isascii() or not first.isdigit() or not cold.isdigit() or int(first)<=0 or int(cold)<=0 or first == cold:
        return False
    elapsed=p.get('transferReadMillis')
    return type(elapsed) is int and 0 < elapsed < 30_000
