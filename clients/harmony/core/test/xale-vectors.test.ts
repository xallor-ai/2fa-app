// Consumes protocol/vectors/crypto/xale-v1.json (Python hashlib.scrypt + cryptography AES-GCM).
import test from 'node:test';
import assert from 'node:assert/strict';
import { crypto, readJson } from './support';
import { EnvelopeError, open, openWithPassword, seal, sealInternal, sealWithPassword } from '../src/main/ets/crypto/envelope';
import { bytesToHex, hexToBytes, utf8Encode } from '../src/main/ets/util/bytes';

const vectors = readJson('protocol/vectors/crypto/xale-v1.json');

test('raw-key envelopes open and re-seal byte-for-byte with the fixed nonce', () => {
  for (const v of vectors.raw) {
    const key = hexToBytes(v.keyHex);
    const envelope = hexToBytes(v.envelopeHex);
    assert.equal(bytesToHex(open(crypto, envelope, key, v.context)), v.plaintextHex, v.id);
    const rebuilt = sealInternal(crypto, hexToBytes(v.plaintextHex), key, v.context, 0, 0, new Uint8Array(16), hexToBytes(v.nonceHex));
    assert.equal(bytesToHex(rebuilt), v.envelopeHex, v.id);
  }
});

test('password envelopes (scrypt N=32768 r=8 p=1) open and re-seal byte-for-byte', () => {
  for (const v of vectors.password) {
    const envelope = hexToBytes(v.envelopeHex);
    assert.equal(bytesToHex(openWithPassword(crypto, envelope, v.password, v.context)), v.plaintextHex, v.id);
    const key = crypto.scrypt(utf8Encode(v.password), hexToBytes(v.saltHex), 32768, 8, 1, 32);
    const rebuilt = sealInternal(crypto, hexToBytes(v.plaintextHex), key, v.context, 1, 32768, hexToBytes(v.saltHex), hexToBytes(v.nonceHex));
    assert.equal(bytesToHex(rebuilt), v.envelopeHex, v.id);
  }
});

test('every rejection vector fails with the generic envelope error', () => {
  assert.ok(vectors.rejects.length >= 20);
  for (const v of vectors.rejects) {
    const run = (): Uint8Array =>
      v.mode === 'raw'
        ? open(crypto, hexToBytes(v.envelopeHex), hexToBytes(v.keyHex), v.context)
        : openWithPassword(crypto, hexToBytes(v.envelopeHex), v.password, v.context);
    assert.throws(run, (error: unknown) => error instanceof EnvelopeError && error.message === 'Invalid encrypted data or credentials', v.id);
  }
});

test('fresh seals use fresh nonces and round-trip; password seal enforces its length rule', () => {
  const key = crypto.randomBytes(32);
  const first = seal(crypto, utf8Encode('data'), key, 'xallor:test:ctx');
  const second = seal(crypto, utf8Encode('data'), key, 'xallor:test:ctx');
  assert.notEqual(bytesToHex(first), bytesToHex(second));
  assert.equal(bytesToHex(open(crypto, first, key, 'xallor:test:ctx')), bytesToHex(utf8Encode('data')));
  assert.throws(() => sealWithPassword(crypto, new Uint8Array(0), 'short', 'xallor:backup:v1'), /12 to 1024/);
  const sealed = sealWithPassword(crypto, utf8Encode('payload'), 'a sufficiently long password', 'xallor:backup:v1');
  assert.equal(bytesToHex(openWithPassword(crypto, sealed, 'a sufficiently long password', 'xallor:backup:v1')), bytesToHex(utf8Encode('payload')));
});
