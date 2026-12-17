import test from 'node:test';
import assert from 'node:assert/strict';
import { argon2Sync, createHash, randomBytes, scryptSync } from 'node:crypto';
import { blake2b } from '../src/main/ets/crypto/blake2b';
import { argon2id } from '../src/main/ets/crypto/argon2';
import { scrypt } from '../src/main/ets/crypto/scrypt';
import { bytesToHex, utf8Encode } from '../src/main/ets/util/bytes';

test('BLAKE2b-512 known answer and node:crypto agreement across block boundaries', () => {
  assert.equal(
    bytesToHex(blake2b(utf8Encode('abc'), 64)),
    'ba80a53f981c4d0d6a2797b69f12f6e94c212f14685ac4b74b12bb6fdbffa2d17d87c5392aab792dc252d5de4533cc9518d38aa8dbf1925ab92386edd4009923',
  );
  for (const length of [0, 1, 127, 128, 129, 255, 256, 257, 1000, 4096]) {
    const data = new Uint8Array(randomBytes(length));
    assert.equal(bytesToHex(blake2b(data, 64)), createHash('blake2b512').update(data).digest('hex'), `length ${length}`);
  }
});

function nodeArgon2(password: Uint8Array, salt: Uint8Array, memory: number, passes: number, parallelism: number, tagLength: number): string {
  return Buffer.from(
    argon2Sync('argon2id', { message: password, nonce: salt, parallelism, tagLength, memory, passes }),
  ).toString('hex');
}

test('Argon2id matches node:crypto for single-lane, multi-lane and small-memory inputs', () => {
  const cases: Array<[number, number, number, number]> = [
    [64, 1, 1, 32],
    [64, 3, 1, 32],
    [128, 2, 2, 32],
    [256, 3, 4, 16],
    [256, 2, 1, 80],
    [1024, 3, 1, 32],
  ];
  for (const [memory, passes, parallelism, tagLength] of cases) {
    const password = new Uint8Array(randomBytes(19));
    const salt = new Uint8Array(randomBytes(16));
    assert.equal(
      bytesToHex(argon2id(password, salt, memory, passes, parallelism, tagLength)),
      nodeArgon2(password, salt, memory, passes, parallelism, tagLength),
      `m=${memory} t=${passes} p=${parallelism} T=${tagLength}`,
    );
  }
});

test('Argon2id fixed account profile (64 MiB, t=3, p=1, 32 bytes) equals node:crypto', () => {
  // The account profile never uses secret/associated data, so those inputs are not exposed.
  const password = utf8Encode('Xallor public vector 2026 中文🔑');
  const salt = Uint8Array.from({ length: 32 }, (_, i) => 0x40 + i);
  assert.equal(bytesToHex(argon2id(password, salt, 65536, 3, 1, 32)), nodeArgon2(password, salt, 65536, 3, 1, 32));
});

test('scrypt matches node:crypto (RFC 7914 style parameters and the XALE N=32768, r=8, p=1 profile)', () => {
  const cases: Array<[number, number, number, number]> = [
    [16, 1, 1, 64],
    [1024, 8, 16, 64],
    [32768, 8, 1, 32],
  ];
  for (const [n, r, p, length] of cases) {
    const password = new Uint8Array(randomBytes(13));
    const salt = new Uint8Array(randomBytes(16));
    assert.equal(
      bytesToHex(scrypt(password, salt, n, r, p, length)),
      scryptSync(password, salt, length, { N: n, r, p, maxmem: 256 * 1024 * 1024 }).toString('hex'),
      `N=${n} r=${r} p=${p}`,
    );
  }
});
