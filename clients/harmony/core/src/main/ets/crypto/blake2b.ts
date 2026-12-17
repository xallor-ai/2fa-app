// Portable BLAKE2b (RFC 7693), unkeyed, variable digest length 1..64. Needed by Argon2.
// 64-bit words are kept as (lo, hi) pairs of 32-bit integers in a flat Int32Array.
import { SHA512_H } from './sha-constants';
import { ensure } from '../util/bytes';

const SIGMA: number[][] = [
  [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15],
  [14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3],
  [11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4],
  [7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8],
  [9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13],
  [2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9],
  [12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11],
  [13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10],
  [6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5],
  [10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0],
];

// BLAKE2b IV equals the SHA-512 initial hash; SHA512_H is stored as (hi, lo) pairs.
const IV = new Int32Array(16);
for (let i = 0; i < 8; i++) {
  IV[i * 2] = SHA512_H[i * 2 + 1];
  IV[i * 2 + 1] = SHA512_H[i * 2];
}

const TWO32 = 4294967296;

function g(v: Int32Array, a: number, b: number, c: number, d: number, m: Int32Array, x: number, y: number): void {
  let lo = (v[a] >>> 0) + (v[b] >>> 0) + (m[x] >>> 0);
  let hi = (v[a + 1] >>> 0) + (v[b + 1] >>> 0) + (m[x + 1] >>> 0) + Math.floor(lo / TWO32);
  v[a] = lo | 0;
  v[a + 1] = hi | 0;
  let tl = v[d] ^ v[a];
  let th = v[d + 1] ^ v[a + 1];
  v[d] = th;
  v[d + 1] = tl;
  lo = (v[c] >>> 0) + (v[d] >>> 0);
  hi = (v[c + 1] >>> 0) + (v[d + 1] >>> 0) + Math.floor(lo / TWO32);
  v[c] = lo | 0;
  v[c + 1] = hi | 0;
  tl = v[b] ^ v[c];
  th = v[b + 1] ^ v[c + 1];
  v[b] = (tl >>> 24) | (th << 8);
  v[b + 1] = (th >>> 24) | (tl << 8);
  lo = (v[a] >>> 0) + (v[b] >>> 0) + (m[y] >>> 0);
  hi = (v[a + 1] >>> 0) + (v[b + 1] >>> 0) + (m[y + 1] >>> 0) + Math.floor(lo / TWO32);
  v[a] = lo | 0;
  v[a + 1] = hi | 0;
  tl = v[d] ^ v[a];
  th = v[d + 1] ^ v[a + 1];
  v[d] = (tl >>> 16) | (th << 16);
  v[d + 1] = (th >>> 16) | (tl << 16);
  lo = (v[c] >>> 0) + (v[d] >>> 0);
  hi = (v[c + 1] >>> 0) + (v[d + 1] >>> 0) + Math.floor(lo / TWO32);
  v[c] = lo | 0;
  v[c + 1] = hi | 0;
  tl = v[b] ^ v[c];
  th = v[b + 1] ^ v[c + 1];
  v[b] = (tl << 1) | (th >>> 31);
  v[b + 1] = (th << 1) | (tl >>> 31);
}

function compress(h: Int32Array, block: Int32Array, counterLo: number, counterHi: number, last: boolean): void {
  const v = new Int32Array(32);
  for (let i = 0; i < 16; i++) {
    v[i] = h[i];
    v[16 + i] = IV[i];
  }
  v[24] ^= counterLo | 0;
  v[25] ^= counterHi | 0;
  if (last) {
    v[28] = ~v[28];
    v[29] = ~v[29];
  }
  for (let round = 0; round < 12; round++) {
    const s = SIGMA[round % 10];
    g(v, 0, 8, 16, 24, block, s[0] * 2, s[1] * 2);
    g(v, 2, 10, 18, 26, block, s[2] * 2, s[3] * 2);
    g(v, 4, 12, 20, 28, block, s[4] * 2, s[5] * 2);
    g(v, 6, 14, 22, 30, block, s[6] * 2, s[7] * 2);
    g(v, 0, 10, 20, 30, block, s[8] * 2, s[9] * 2);
    g(v, 2, 12, 22, 24, block, s[10] * 2, s[11] * 2);
    g(v, 4, 14, 16, 26, block, s[12] * 2, s[13] * 2);
    g(v, 6, 8, 18, 28, block, s[14] * 2, s[15] * 2);
  }
  for (let i = 0; i < 16; i++) {
    h[i] ^= v[i] ^ v[16 + i];
  }
}

function loadBlock(data: Uint8Array, offset: number, length: number, out: Int32Array): void {
  const padded = new Uint8Array(128);
  padded.set(data.subarray(offset, offset + length));
  for (let i = 0; i < 32; i++) {
    out[i] = padded[i * 4] | (padded[i * 4 + 1] << 8) | (padded[i * 4 + 2] << 16) | (padded[i * 4 + 3] << 24);
  }
}

export function blake2b(data: Uint8Array, outLength: number): Uint8Array {
  ensure(outLength >= 1 && outLength <= 64, 'Invalid BLAKE2b digest length');
  const h = Int32Array.from(IV.subarray(0, 16));
  h[0] ^= 0x01010000 ^ outLength;
  const block = new Int32Array(32);
  let offset = 0;
  while (data.length - offset > 128) {
    loadBlock(data, offset, 128, block);
    offset += 128;
    compress(h, block, offset % TWO32, Math.floor(offset / TWO32), false);
  }
  const remaining = data.length - offset;
  loadBlock(data, offset, remaining, block);
  compress(h, block, data.length % TWO32, Math.floor(data.length / TWO32), true);
  const out = new Uint8Array(64);
  for (let i = 0; i < 16; i++) {
    out[i * 4] = h[i] & 255;
    out[i * 4 + 1] = (h[i] >>> 8) & 255;
    out[i * 4 + 2] = (h[i] >>> 16) & 255;
    out[i * 4 + 3] = (h[i] >>> 24) & 255;
  }
  return out.slice(0, outLength);
}
