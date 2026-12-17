// Consumes protocol/vectors/otp/totp-v1.json (generated independently by scripts/harmony-vectors.py).
import test from 'node:test';
import assert from 'node:assert/strict';
import { readJson } from './support';
import { base32Decode, base32Encode } from '../src/main/ets/otp/base32';
import type { OtpAlgorithm } from '../src/main/ets/otp/totp';
import { generateTotp, remainingSeconds, validateParameters } from '../src/main/ets/otp/totp';
import { bytesToHex, hexToBytes } from '../src/main/ets/util/bytes';

const vectors = readJson('protocol/vectors/otp/totp-v1.json');

test('every TOTP vector (RFC 6238 appendix B and edge cases) is reproduced', () => {
  // 3 algorithms x 6 RFC instants x {8,6} digits + 3 x 6 edge cases.
  assert.equal(vectors.totp.length, 54);
  for (const v of vectors.totp) {
    const code = generateTotp(
      hexToBytes(v.secretHex),
      { algorithm: v.algorithm as OtpAlgorithm, digits: v.digits, periodSeconds: v.period },
      v.time,
    );
    assert.equal(code, v.expected, v.id);
  }
});

test('remaining seconds follow the period boundary rules', () => {
  for (const v of vectors.remainingSeconds) {
    assert.equal(remainingSeconds(v.period, v.time), v.expected, `${v.period}/${v.time}`);
  }
  assert.throws(() => remainingSeconds(0, 1));
  assert.throws(() => remainingSeconds(30, -1));
});

test('invalid parameters and pre-epoch or non-integral clocks are rejected', () => {
  for (const p of vectors.rejectedParameters) {
    assert.throws(() => validateParameters({ algorithm: p.algorithm, digits: p.digits, periodSeconds: p.period }), `${JSON.stringify(p)}`);
  }
  const secret = hexToBytes('3132333435363738393031323334353637383930');
  for (const time of [...vectors.rejectedTimes, 1.5, Number.NaN, 2 ** 53]) {
    assert.throws(() => generateTotp(secret, { algorithm: 'SHA1', digits: 6, periodSeconds: 30 }, time), `${time}`);
  }
});

test('Base32 canonical vectors decode (padded, unpadded, lowercase) and encode canonically', () => {
  for (const v of vectors.base32.valid) {
    assert.equal(bytesToHex(base32Decode(v.encoded)), v.plainHex);
    assert.equal(bytesToHex(base32Decode(v.canonical)), v.plainHex);
    assert.equal(bytesToHex(base32Decode(v.canonical.toLowerCase())), v.plainHex);
    assert.equal(base32Encode(hexToBytes(v.plainHex)), v.canonical);
  }
});

test('malformed Base32 is rejected', () => {
  for (const text of vectors.base32.malformed) {
    assert.throws(() => base32Decode(text), JSON.stringify(text));
  }
});

test('all byte values round trip through Base32 for sizes 1..128', () => {
  for (let size = 1; size <= 128; size++) {
    const bytes = Uint8Array.from({ length: size }, (_, i) => (i * 53) % 256);
    assert.deepEqual(base32Decode(base32Encode(bytes)), bytes);
  }
});
