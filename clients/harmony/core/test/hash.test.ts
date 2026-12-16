import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash, createHmac, hkdfSync, pbkdf2Sync, randomBytes } from 'node:crypto';
import { sha1, sha256, sha512, hmac, hkdfSha256, pbkdf2HmacSha256 } from '../src/main/ets/crypto/sha';
import { bytesToHex, hexToBytes, utf8Encode } from '../src/main/ets/util/bytes';

const ALGOS: Array<['SHA1' | 'SHA256' | 'SHA512', string, (d: Uint8Array) => Uint8Array]> = [
  ['SHA1', 'sha1', sha1],
  ['SHA256', 'sha256', sha256],
  ['SHA512', 'sha512', sha512],
];

test('SHA-2/SHA-1 known answers (FIPS 180-4 examples)', () => {
  assert.equal(bytesToHex(sha1(utf8Encode('abc'))), 'a9993e364706816aba3e25717850c26c9cd0d89d');
  assert.equal(bytesToHex(sha256(utf8Encode('abc'))), 'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad');
  assert.equal(
    bytesToHex(sha512(utf8Encode('abc'))),
    'ddaf35a193617abacc417349ae20413112e6fa4e89a97ea20a9eeee64b55d39a2192992a274fc1a836ba3c23a3feebbd454d4423643ce80e2a9ac94fa54ca49f',
  );
});

test('hashes match node:crypto across padding boundaries', () => {
  for (const [, node, fn] of ALGOS) {
    for (let length = 0; length <= 300; length++) {
      const data = new Uint8Array(randomBytes(length));
      assert.equal(bytesToHex(fn(data)), createHash(node).update(data).digest('hex'), `${node} length ${length}`);
    }
    const large = new Uint8Array(randomBytes(100_003));
    assert.equal(bytesToHex(fn(large)), createHash(node).update(large).digest('hex'), `${node} large`);
  }
});

test('HMAC matches node:crypto including keys longer than the block size', () => {
  for (const [name, node] of ALGOS) {
    for (const keyLength of [1, 20, 63, 64, 65, 128, 129, 300]) {
      const key = new Uint8Array(randomBytes(keyLength));
      const data = new Uint8Array(randomBytes(77));
      assert.equal(bytesToHex(hmac(name, key, data)), createHmac(node, key).update(data).digest('hex'), `${node} key ${keyLength}`);
    }
  }
});

test('HKDF-SHA256 matches RFC 5869 test case 1 and node:crypto with empty salt', () => {
  const okm = hkdfSha256(
    hexToBytes('0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b'),
    hexToBytes('000102030405060708090a0b0c'),
    hexToBytes('f0f1f2f3f4f5f6f7f8f9'),
    42,
  );
  assert.equal(bytesToHex(okm), '3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865');
  for (const length of [1, 32, 33, 64, 100]) {
    const ikm = new Uint8Array(randomBytes(32));
    const info = utf8Encode('xallor:account:v1:password-key:a:b');
    const expected = Buffer.from(hkdfSync('sha256', ikm, Buffer.alloc(0), info, length)).toString('hex');
    assert.equal(bytesToHex(hkdfSha256(ikm, new Uint8Array(0), info, length)), expected, `length ${length}`);
  }
});

test('PBKDF2-HMAC-SHA256 matches node:crypto', () => {
  for (const [iterations, length] of [[1, 32], [1, 1024], [2, 50], [5, 64]] as Array<[number, number]>) {
    const password = new Uint8Array(randomBytes(11));
    const salt = new Uint8Array(randomBytes(16));
    assert.equal(
      bytesToHex(pbkdf2HmacSha256(password, salt, iterations, length)),
      pbkdf2Sync(password, salt, iterations, length, 'sha256').toString('hex'),
    );
  }
});
