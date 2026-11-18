"""Independent public XALE v1 backup reader using OpenSSL, not production BC.

Only the test's public file/password are accepted by verify_public_backup. No
product-private files or plaintext are written, and failures never echo content.
Install the hash-pinned requirements-crypto.txt before this optional suite.
"""
import base64
import hashlib
import json
import struct
import uuid

PASSWORD = 'public-release-backup-password-123'
SECRET = 'GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ'
HEADER = struct.Struct('>4sBBI16s12sI')


def decrypt_public_backup(data, password=PASSWORD):
    import cryptography
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM
    if cryptography.__version__ != '49.0.0':
        raise ValueError('Use the pinned independent oracle environment')
    if len(data) < 58 or len(data) > 8*1024*1024+58:
        raise ValueError('Invalid public backup length')
    magic, version, mode, cost, salt, nonce, length = HEADER.unpack(data[:HEADER.size])
    if (magic, version, mode, cost) != (b'XALE', 1, 1, 32768) or length != len(data)-HEADER.size:
        raise ValueError('Unsupported public backup envelope')
    key = hashlib.scrypt(password.encode('utf-8'), salt=salt, n=cost, r=8, p=1, dklen=32, maxmem=128*1024*1024)
    try:
        plain = AESGCM(key).decrypt(nonce, data[HEADER.size:], data[:HEADER.size]+b'xallor:backup:v1')
        return json.loads(plain.decode('utf-8'))
    except Exception:
        raise ValueError('Public backup authentication or decoding failed') from None


def verify_public_backup(data):
    value = decrypt_public_backup(data)
    if value.get('version') != 1 or len(value.get('entries', [])) != 1 or len(value.get('groups', [])) != 1:
        raise ValueError('Unexpected public backup document')
    token, group = value['entries'][0], value['groups'][0]
    expected = dict(issuer='Release Backup', account='release-backup-user', alias='release-backup-alias',
                    secret=SECRET, algorithm='SHA512', digits=8, period=45, iconId='github')
    if any(token.get(k) != v for k,v in expected.items()) or group.get('name') != 'Backup' or token.get('groupId') != group.get('id'):
        raise ValueError('Public backup credential or metadata mismatch')
    for identifier in (token.get('id'), group.get('id')):
        if not isinstance(identifier, str) or str(uuid.UUID(identifier)) != identifier:
            raise ValueError('Non-canonical public identifier')
    if value.get('deletions') or value.get('pendingUndo') is not None:
        raise ValueError('Deleted credentials leaked into portable backup')
    if SECRET.encode() in data or base64.b32decode(SECRET) in data:
        raise ValueError('Unexpected known plaintext bytes in public backup')
    # A control on the actual ciphertext prevents a reader that ignores password/tag.
    try: decrypt_public_backup(data, 'wrong-public-password')
    except ValueError: pass
    else: raise ValueError('Independent reader accepted an incorrect password')
    return dict(passed=True, oracle='cryptography49.0.0/OpenSSL+hashlib.scrypt', exportedSha256=hashlib.sha256(data).hexdigest(),
                portableCredentialVerified=True, nonDefaultParametersVerified=True, groupAliasIconVerified=True,
                deletedSnapshotsAbsent=True, wrongPasswordControlRejected=True, productionPrivateFilesRead=False)


def verify_release_backup_proof(p):
    from owned_device_precondition import verify_owned_initial_device
    from app_credential_proof import verify_app_credential_surface
    if not verify_owned_initial_device(p.get('initialDevicePrecondition')): return False
    if not verify_app_credential_surface(p.get('appCredentialSurface'), 9, 0, 0): return False
    if type(p.get('proofVersion')) is not int or p['proofVersion'] != 1 or p.get('scenario') != 'release-backup': return False
    required=('passed','protectedExportSaved','independentSafRead','deletedColdVerified','undoExpiredNaturally',
              'wrongPasswordRejected','cancelPreviewKeptEmpty','restoreCommittedAndOtpVerified','duplicateRestoreDisabled',
              'coldRestoredOtpAndMetadata','restoredIconAndGroupVerified','restoredUriVerified','fixtureDocumentRemoved','appLock')
    if any(p.get(k) is not True for k in required): return False
    if any(p.get(k) is not False for k in ('appDebuggable','privateAppFilesRead','productionDebugHooksUsed')): return False
    uids=(p.get('driverUid'),p.get('appUid'))
    if any(type(u) is not int or u<10000 for u in uids) or uids[0]==uids[1]: return False
    if type(p.get('systemPinInputs')) is not int or p['systemPinInputs'] != 9: return False
    pids=(p.get('firstPid'),p.get('deletedPid'),p.get('restoredPid'))
    return all(isinstance(v,str) and v.isascii() and v.isdigit() and int(v)>0 for v in pids) and len(set(pids))==3
