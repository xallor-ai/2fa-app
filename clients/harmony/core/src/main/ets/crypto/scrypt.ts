// Portable scrypt (RFC 7914) over PBKDF2-HMAC-SHA256 and Salsa20/8. Used only for the XALE
// password mode (N=32768, r=8, p=1), which is fixed by the format and bounded before any allocation.
import { pbkdf2HmacSha256 } from './sha';
import { ensure } from '../util/bytes';

function rotl(x: number, n: number): number {
  return (x << n) | (x >>> (32 - n));
}

function salsa8(b: Int32Array, offset: number, x: Int32Array): void {
  for (let i = 0; i < 16; i++) {
    x[i] = b[offset + i];
  }
  for (let i = 0; i < 8; i += 2) {
    x[4] ^= rotl((x[0] + x[12]) | 0, 7);
    x[8] ^= rotl((x[4] + x[0]) | 0, 9);
    x[12] ^= rotl((x[8] + x[4]) | 0, 13);
    x[0] ^= rotl((x[12] + x[8]) | 0, 18);
    x[9] ^= rotl((x[5] + x[1]) | 0, 7);
    x[13] ^= rotl((x[9] + x[5]) | 0, 9);
    x[1] ^= rotl((x[13] + x[9]) | 0, 13);
    x[5] ^= rotl((x[1] + x[13]) | 0, 18);
    x[14] ^= rotl((x[10] + x[6]) | 0, 7);
    x[2] ^= rotl((x[14] + x[10]) | 0, 9);
    x[6] ^= rotl((x[2] + x[14]) | 0, 13);
    x[10] ^= rotl((x[6] + x[2]) | 0, 18);
    x[3] ^= rotl((x[15] + x[11]) | 0, 7);
    x[7] ^= rotl((x[3] + x[15]) | 0, 9);
    x[11] ^= rotl((x[7] + x[3]) | 0, 13);
    x[15] ^= rotl((x[11] + x[7]) | 0, 18);
    x[1] ^= rotl((x[0] + x[3]) | 0, 7);
    x[2] ^= rotl((x[1] + x[0]) | 0, 9);
    x[3] ^= rotl((x[2] + x[1]) | 0, 13);
    x[0] ^= rotl((x[3] + x[2]) | 0, 18);
    x[6] ^= rotl((x[5] + x[4]) | 0, 7);
    x[7] ^= rotl((x[6] + x[5]) | 0, 9);
    x[4] ^= rotl((x[7] + x[6]) | 0, 13);
    x[5] ^= rotl((x[4] + x[7]) | 0, 18);
    x[11] ^= rotl((x[10] + x[9]) | 0, 7);
    x[8] ^= rotl((x[11] + x[10]) | 0, 9);
    x[9] ^= rotl((x[8] + x[11]) | 0, 13);
    x[10] ^= rotl((x[9] + x[8]) | 0, 18);
    x[12] ^= rotl((x[15] + x[14]) | 0, 7);
    x[13] ^= rotl((x[12] + x[15]) | 0, 9);
    x[14] ^= rotl((x[13] + x[12]) | 0, 13);
    x[15] ^= rotl((x[14] + x[13]) | 0, 18);
  }
  for (let i = 0; i < 16; i++) {
    b[offset + i] = (b[offset + i] + x[i]) | 0;
  }
}

/** BlockMix over 2r 64-byte blocks held as 32r words. `out` receives the shuffled result. */
function blockMix(input: Int32Array, out: Int32Array, r: number, x: Int32Array, work: Int32Array): void {
  for (let i = 0; i < 16; i++) {
    work[i] = input[(2 * r - 1) * 16 + i];
  }
  for (let i = 0; i < 2 * r; i++) {
    for (let k = 0; k < 16; k++) {
      work[k] ^= input[i * 16 + k];
    }
    salsa8(work, 0, x);
    const target = (i % 2 === 0 ? i / 2 : r + (i - 1) / 2) * 16;
    for (let k = 0; k < 16; k++) {
      out[target + k] = work[k];
    }
  }
}

function roMix(block: Int32Array, n: number, r: number): void {
  const words = 32 * r;
  const v = new Int32Array(words * n);
  let current = Int32Array.from(block);
  let next = new Int32Array(words);
  const x = new Int32Array(16);
  const work = new Int32Array(16);
  for (let i = 0; i < n; i++) {
    v.set(current, i * words);
    blockMix(current, next, r, x, work);
    const swap = current;
    current = next;
    next = swap;
  }
  for (let i = 0; i < n; i++) {
    const j = (current[(2 * r - 1) * 16] >>> 0) & (n - 1);
    for (let k = 0; k < words; k++) {
      current[k] ^= v[j * words + k];
    }
    blockMix(current, next, r, x, work);
    const swap = current;
    current = next;
    next = swap;
  }
  block.set(current);
  v.fill(0);
  current.fill(0);
  next.fill(0);
}

export function scrypt(password: Uint8Array, salt: Uint8Array, n: number, r: number, p: number, length: number): Uint8Array {
  ensure(n >= 2 && (n & (n - 1)) === 0 && n <= 1 << 20, 'Invalid scrypt cost');
  ensure(r >= 1 && r <= 32 && p >= 1 && p <= 16 && length >= 1, 'Invalid scrypt parameters');
  const bytes = pbkdf2HmacSha256(password, salt, 1, p * 128 * r);
  const words = new Int32Array(bytes.length / 4);
  for (let i = 0; i < words.length; i++) {
    words[i] = bytes[i * 4] | (bytes[i * 4 + 1] << 8) | (bytes[i * 4 + 2] << 16) | (bytes[i * 4 + 3] << 24);
  }
  for (let i = 0; i < p; i++) {
    const slice = words.subarray(i * 32 * r, (i + 1) * 32 * r);
    roMix(slice, n, r);
  }
  for (let i = 0; i < words.length; i++) {
    bytes[i * 4] = words[i] & 255;
    bytes[i * 4 + 1] = (words[i] >>> 8) & 255;
    bytes[i * 4 + 2] = (words[i] >>> 16) & 255;
    bytes[i * 4 + 3] = (words[i] >>> 24) & 255;
  }
  const out = pbkdf2HmacSha256(password, bytes, 1, length);
  bytes.fill(0);
  words.fill(0);
  return out;
}
