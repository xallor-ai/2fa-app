import test from 'node:test';
import assert from 'node:assert/strict';
import { createCipheriv, createDecipheriv, randomBytes } from 'node:crypto';
import { aesGcmOpen, aesGcmSeal } from '../src/main/ets/crypto/aes-gcm';
import { bytesToHex, hexToBytes } from '../src/main/ets/util/bytes';

test('AES-256-GCM NIST test case 16 (with AAD)', () => {
  const key = hexToBytes('feffe9928665731c6d6a8f9467308308feffe9928665731c6d6a8f9467308308');
  const nonce = hexToBytes('cafebabefacedbaddecaf888');
  const aad = hexToBytes('feedfacedeadbeeffeedfacedeadbeefabaddad2');
  const plaintext = hexToBytes(
    'd9313225f88406e5a55909c5aff5269a86a7a9531534f7da2e4c303d8a318a721c3c0c95956809532fcf0e2449a6b525b16aedf5aa0de657ba637b39',
  );
  const sealed = aesGcmSeal(key, nonce, aad, plaintext);
  assert.equal(
    bytesToHex(sealed),
    '522dc1f099567d07f47f37a32a84427d643a8cdcbfe5c0c97598a2bd2555d1aa8cb08e48590dbb3da7b08b1056828838c5f61e6393ba7a0abcc9f662' +
      '76fc6ece0f4e1768cddf8853bb2d551b',
  );
  assert.equal(bytesToHex(aesGcmOpen(key, nonce, aad, sealed)), bytesToHex(plaintext));
});

test('AES-256-GCM matches node:crypto for many lengths and AAD sizes', () => {
  for (const length of [0, 1, 15, 16, 17, 31, 32, 33, 100, 1000]) {
    for (const aadLength of [0, 1, 16, 42, 70]) {
      const key = new Uint8Array(randomBytes(32));
      const nonce = new Uint8Array(randomBytes(12));
      const aad = new Uint8Array(randomBytes(aadLength));
      const plaintext = new Uint8Array(randomBytes(length));
      const cipher = createCipheriv('aes-256-gcm', key, nonce);
      cipher.setAAD(aad);
      const expected = Buffer.concat([cipher.update(plaintext), cipher.final(), cipher.getAuthTag()]);
      const sealed = aesGcmSeal(key, nonce, aad, plaintext);
      assert.equal(bytesToHex(sealed), expected.toString('hex'), `len ${length} aad ${aadLength}`);
      const decipher = createDecipheriv('aes-256-gcm', key, nonce);
      decipher.setAAD(aad);
      decipher.setAuthTag(Buffer.from(sealed.subarray(sealed.length - 16)));
      const back = Buffer.concat([decipher.update(sealed.subarray(0, sealed.length - 16)), decipher.final()]);
      assert.equal(back.toString('hex'), bytesToHex(plaintext));
      assert.equal(bytesToHex(aesGcmOpen(key, nonce, aad, sealed)), bytesToHex(plaintext));
    }
  }
});

test('AES-GCM rejects any modified byte, wrong AAD and short input', () => {
  const key = new Uint8Array(randomBytes(32));
  const nonce = new Uint8Array(randomBytes(12));
  const aad = Uint8Array.of(1, 2, 3);
  const sealed = aesGcmSeal(key, nonce, aad, new Uint8Array(randomBytes(40)));
  for (let i = 0; i < sealed.length; i++) {
    const changed = Uint8Array.from(sealed);
    changed[i] ^= 1;
    assert.throws(() => aesGcmOpen(key, nonce, aad, changed), /Invalid encrypted data or credentials/, `byte ${i}`);
  }
  assert.throws(() => aesGcmOpen(key, nonce, Uint8Array.of(9), sealed));
  assert.throws(() => aesGcmOpen(key, nonce, aad, sealed.subarray(0, 15)));
});
