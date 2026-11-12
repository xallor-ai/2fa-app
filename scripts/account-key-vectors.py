"""Independent public v1 fixture, using cryptography/OpenSSL (not the production BC code).

Reproduce with Python cryptography==49.0.0. No real passwords or keys are read.
Run --write only when deliberately publishing a format fixture; default verifies it.
"""
import argparse
import base64
import json
import struct
from pathlib import Path

import cryptography
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.argon2 import Argon2id
from cryptography.hazmat.primitives.kdf.hkdf import HKDF


def b64(value):
    return base64.urlsafe_b64encode(value).decode('ascii').rstrip('=')


def expand(key, info):
    return HKDF(algorithm=hashes.SHA256(), length=32, salt=None, info=info.encode()).derive(key)


def seal(plaintext, key, context):
    # Fixed nonce ONLY for this public, deterministic, non-production vector.
    nonce = bytes(range(12))
    header = b'XALE' + bytes([1, 0]) + struct.pack('>I', 0) + bytes(16) + nonce + struct.pack('>I', len(plaintext) + 16)
    return header + AESGCM(key).encrypt(nonce, plaintext, header + context.encode())


def vector():
    account = '11111111-1111-4111-8111-111111111111'
    vault = '22222222-2222-4222-8222-222222222222'
    recovery_id = '33333333-3333-4333-8333-333333333333'
    profile = 'argon2id-v19-m65536-t3-p1-hkdf-sha256-v1'
    password = 'Xallor public vector 2026 中文🔑'
    salt, root, recovery = bytes(range(64, 96)), bytes(range(32)), bytes(range(32, 64))
    derived = Argon2id(salt=salt, length=32, iterations=3, lanes=1, memory_cost=65536).derive(password.encode())
    context = lambda purpose: f'xallor:account:v1:{purpose}:{account}:{vault}'
    auth = expand(derived, context('password-auth'))
    wrapping = expand(derived, context('password-key'))
    password_context = context('password-wrap') + f':{profile}:{b64(salt)}'
    recovery_context = context('recovery-wrap') + ':' + recovery_id
    data = b'public snapshot fixture; never a production vault'
    bundle = {
        'scope': {'accountId': account, 'vaultId': vault},
        'password': {'salt': b64(salt), 'profile': profile},
        'recoveryId': recovery_id,
        'passwordWrap': b64(seal(root, wrapping, password_context)),
        'recoveryWrap': b64(seal(root, expand(recovery, recovery_context), recovery_context)),
        'version': 1,
    }
    return {
        'generator': 'Python cryptography 49.0.0 / OpenSSL; all inputs public',
        'password': password, 'argon2': derived.hex(), 'authentication': auth.hex(),
        'root': root.hex(), 'recovery': 'xrk1_' + b64(recovery), 'bundle': bundle,
        'managementProof': expand(root, context('key-management')).hex(),
        'epoch': 7, 'revision': 23, 'plaintext': data.decode(),
        'snapshot': b64(seal(data, expand(root, context('snapshot-key') + ':7'), context('snapshot') + ':7:23')),
    }


if __name__ == '__main__':
    if cryptography.__version__ != '49.0.0':
        raise SystemExit('Reproduce this fixture with cryptography==49.0.0')
    parser = argparse.ArgumentParser()
    parser.add_argument('--write', action='store_true')
    args = parser.parse_args()
    target = Path(__file__).resolve().parents[1] / 'core/account/src/test/resources/account-key-v1.json'
    result = vector()
    if args.write:
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    else:
        assert json.loads(target.read_text(encoding='utf-8')) == result, 'Account format fixture mismatch'
    print('Public account-key v1 fixture verified' if not args.write else 'Public account-key v1 fixture written')
