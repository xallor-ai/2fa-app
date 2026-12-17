// Portable AES-256-GCM (NIST SP 800-38D), 96-bit nonce, 128-bit tag. Reference implementation
// for vectors and as the fallback when a platform primitive is unavailable. Not constant-time with
// respect to cache timing (table-free S-box lookups still index memory); platform crypto
// (cryptoFramework) is preferred for production bulk data, see entry/…/NativeCrypto.
import { constantTimeEqual, ensure, XallorError } from '../util/bytes';

const SBOX = new Uint8Array(256);
(function initSbox(): void {
  let p = 1;
  let q = 1;
  do {
    p = (p ^ ((p << 1) & 0xff) ^ ((p & 0x80) !== 0 ? 0x1b : 0)) & 0xff; // p *= 3
    q ^= q << 1;
    q ^= q << 2;
    q ^= q << 4;
    q &= 0xff;
    if ((q & 0x80) !== 0) {
      q ^= 0x09; // q /= 3
    }
    const rotl8 = (x: number, s: number): number => ((x << s) | (x >> (8 - s))) & 0xff;
    SBOX[p] = (q ^ rotl8(q, 1) ^ rotl8(q, 2) ^ rotl8(q, 3) ^ rotl8(q, 4) ^ 0x63) & 0xff;
  } while (p !== 1);
  SBOX[0] = 0x63;
})();

function xtime(x: number): number {
  return ((x << 1) ^ ((x & 0x80) !== 0 ? 0x1b : 0)) & 0xff;
}

/** AES-256 key expansion: 15 round keys of 16 bytes. */
function expandKey(key: Uint8Array): Uint8Array {
  ensure(key.length === 32, 'Invalid key size');
  const words = new Uint8Array(240);
  words.set(key);
  let rcon = 1;
  for (let i = 8; i < 60; i++) {
    let t0 = words[(i - 1) * 4];
    let t1 = words[(i - 1) * 4 + 1];
    let t2 = words[(i - 1) * 4 + 2];
    let t3 = words[(i - 1) * 4 + 3];
    if (i % 8 === 0) {
      const tmp = t0;
      t0 = SBOX[t1] ^ rcon;
      t1 = SBOX[t2];
      t2 = SBOX[t3];
      t3 = SBOX[tmp];
      rcon = xtime(rcon);
    } else if (i % 8 === 4) {
      t0 = SBOX[t0];
      t1 = SBOX[t1];
      t2 = SBOX[t2];
      t3 = SBOX[t3];
    }
    words[i * 4] = words[(i - 8) * 4] ^ t0;
    words[i * 4 + 1] = words[(i - 8) * 4 + 1] ^ t1;
    words[i * 4 + 2] = words[(i - 8) * 4 + 2] ^ t2;
    words[i * 4 + 3] = words[(i - 8) * 4 + 3] ^ t3;
  }
  return words;
}

function encryptBlock(roundKeys: Uint8Array, input: Uint8Array, out: Uint8Array): void {
  const s = new Uint8Array(16);
  for (let i = 0; i < 16; i++) {
    s[i] = input[i] ^ roundKeys[i];
  }
  const t = new Uint8Array(16);
  for (let round = 1; round <= 14; round++) {
    // SubBytes + ShiftRows (column-major state: index = col * 4 + row)
    for (let col = 0; col < 4; col++) {
      for (let row = 0; row < 4; row++) {
        t[col * 4 + row] = SBOX[s[((col + row) % 4) * 4 + row]];
      }
    }
    if (round < 14) {
      for (let col = 0; col < 4; col++) {
        const a0 = t[col * 4];
        const a1 = t[col * 4 + 1];
        const a2 = t[col * 4 + 2];
        const a3 = t[col * 4 + 3];
        const all = a0 ^ a1 ^ a2 ^ a3;
        s[col * 4] = a0 ^ all ^ xtime(a0 ^ a1);
        s[col * 4 + 1] = a1 ^ all ^ xtime(a1 ^ a2);
        s[col * 4 + 2] = a2 ^ all ^ xtime(a2 ^ a3);
        s[col * 4 + 3] = a3 ^ all ^ xtime(a3 ^ a0);
      }
    } else {
      s.set(t);
    }
    for (let i = 0; i < 16; i++) {
      s[i] ^= roundKeys[round * 16 + i];
    }
  }
  out.set(s);
  s.fill(0);
  t.fill(0);
}

// GHASH state/hash key as four big-endian 32-bit words.
function multiplyH(x: Int32Array, h: Int32Array): void {
  let z0 = 0, z1 = 0, z2 = 0, z3 = 0;
  let v0 = h[0], v1 = h[1], v2 = h[2], v3 = h[3];
  for (let i = 0; i < 128; i++) {
    if (((x[i >>> 5] >>> (31 - (i & 31))) & 1) !== 0) {
      z0 ^= v0;
      z1 ^= v1;
      z2 ^= v2;
      z3 ^= v3;
    }
    const lsb = v3 & 1;
    v3 = (v3 >>> 1) | (v2 << 31);
    v2 = (v2 >>> 1) | (v1 << 31);
    v1 = (v1 >>> 1) | (v0 << 31);
    v0 = v0 >>> 1;
    if (lsb !== 0) {
      v0 ^= 0xe1000000;
    }
  }
  x[0] = z0;
  x[1] = z1;
  x[2] = z2;
  x[3] = z3;
}

function ghash(h: Int32Array, aad: Uint8Array, ciphertext: Uint8Array): Uint8Array {
  const y = new Int32Array(4);
  const absorb = (data: Uint8Array): void => {
    for (let off = 0; off < data.length; off += 16) {
      for (let w = 0; w < 4; w++) {
        let word = 0;
        for (let b = 0; b < 4; b++) {
          const idx = off + w * 4 + b;
          word = (word << 8) | (idx < data.length ? data[idx] : 0);
        }
        y[w] ^= word;
      }
      multiplyH(y, h);
    }
  };
  absorb(aad);
  absorb(ciphertext);
  // 64-bit bit lengths of A and C.
  const aadBits = aad.length * 8;
  const ctBits = ciphertext.length * 8;
  y[0] ^= Math.floor(aadBits / 4294967296);
  y[1] ^= aadBits >>> 0;
  y[2] ^= Math.floor(ctBits / 4294967296);
  y[3] ^= ctBits >>> 0;
  multiplyH(y, h);
  const out = new Uint8Array(16);
  for (let w = 0; w < 4; w++) {
    out[w * 4] = (y[w] >>> 24) & 255;
    out[w * 4 + 1] = (y[w] >>> 16) & 255;
    out[w * 4 + 2] = (y[w] >>> 8) & 255;
    out[w * 4 + 3] = y[w] & 255;
  }
  return out;
}

function toWords(block: Uint8Array): Int32Array {
  return Int32Array.of(
    (block[0] << 24) | (block[1] << 16) | (block[2] << 8) | block[3],
    (block[4] << 24) | (block[5] << 16) | (block[6] << 8) | block[7],
    (block[8] << 24) | (block[9] << 16) | (block[10] << 8) | block[11],
    (block[12] << 24) | (block[13] << 16) | (block[14] << 8) | block[15],
  );
}

function ctr(roundKeys: Uint8Array, nonce: Uint8Array, data: Uint8Array): Uint8Array {
  const out = new Uint8Array(data.length);
  const counter = new Uint8Array(16);
  counter.set(nonce);
  const stream = new Uint8Array(16);
  let value = 2; // J0 uses counter 1 for the tag mask; data starts at 2
  for (let off = 0; off < data.length; off += 16) {
    counter[12] = (value >>> 24) & 255;
    counter[13] = (value >>> 16) & 255;
    counter[14] = (value >>> 8) & 255;
    counter[15] = value & 255;
    encryptBlock(roundKeys, counter, stream);
    const n = Math.min(16, data.length - off);
    for (let i = 0; i < n; i++) {
      out[off + i] = data[off + i] ^ stream[i];
    }
    value = (value + 1) >>> 0;
  }
  stream.fill(0);
  return out;
}

function tagFor(roundKeys: Uint8Array, nonce: Uint8Array, aad: Uint8Array, ciphertext: Uint8Array): Uint8Array {
  const zero = new Uint8Array(16);
  const hBytes = new Uint8Array(16);
  encryptBlock(roundKeys, zero, hBytes);
  const h = toWords(hBytes);
  const s = ghash(h, aad, ciphertext);
  const j0 = new Uint8Array(16);
  j0.set(nonce);
  j0[15] = 1;
  const mask = new Uint8Array(16);
  encryptBlock(roundKeys, j0, mask);
  for (let i = 0; i < 16; i++) {
    s[i] ^= mask[i];
  }
  hBytes.fill(0);
  h.fill(0);
  mask.fill(0);
  return s;
}

/** Returns ciphertext || 16-byte tag. */
export function aesGcmSeal(key: Uint8Array, nonce: Uint8Array, aad: Uint8Array, plaintext: Uint8Array): Uint8Array {
  ensure(nonce.length === 12, 'Invalid nonce size');
  const roundKeys = expandKey(key);
  try {
    const ciphertext = ctr(roundKeys, nonce, plaintext);
    const tag = tagFor(roundKeys, nonce, aad, ciphertext);
    const out = new Uint8Array(ciphertext.length + 16);
    out.set(ciphertext);
    out.set(tag, ciphertext.length);
    return out;
  } finally {
    roundKeys.fill(0);
  }
}

/** Input is ciphertext || tag. Throws a generic error on any authentication failure. */
export function aesGcmOpen(key: Uint8Array, nonce: Uint8Array, aad: Uint8Array, sealed: Uint8Array): Uint8Array {
  if (nonce.length !== 12 || sealed.length < 16) {
    throw new XallorError('Invalid encrypted data or credentials');
  }
  const roundKeys = expandKey(key);
  try {
    const ciphertext = sealed.subarray(0, sealed.length - 16);
    const expected = tagFor(roundKeys, nonce, aad, ciphertext);
    if (!constantTimeEqual(expected, sealed.subarray(sealed.length - 16))) {
      throw new XallorError('Invalid encrypted data or credentials');
    }
    return ctr(roundKeys, nonce, ciphertext);
  } finally {
    roundKeys.fill(0);
  }
}
