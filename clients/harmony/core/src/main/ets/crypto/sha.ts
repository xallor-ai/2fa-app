// Portable SHA-1 / SHA-256 / SHA-512, HMAC and HKDF-SHA256 using only 32-bit integer arithmetic.
// SHA-1 exists solely because RFC 6238 TOTP defaults to HMAC-SHA1; it is never used for new
// signatures. Correctness is established by test/hash.test.ts against node:crypto and RFC vectors.
import { SHA256_H, SHA256_K, SHA512_H, SHA512_K } from './sha-constants';
import { concat, ensure } from '../util/bytes';

export type HashName = 'SHA1' | 'SHA256' | 'SHA512';

// SHA-1/256 append a 64-bit length, SHA-512 a 128-bit length (upper bits are always zero here).
function pad(data: Uint8Array, block: number): Uint8Array {
  const lengthField = block === 128 ? 16 : 8;
  const total = Math.ceil((data.length + 1 + lengthField) / block) * block;
  const out = new Uint8Array(total);
  out.set(data);
  out[data.length] = 0x80;
  const hi = Math.floor(data.length / 0x20000000);
  const lo = (data.length << 3) >>> 0;
  out[total - 8] = (hi >>> 24) & 255;
  out[total - 7] = (hi >>> 16) & 255;
  out[total - 6] = (hi >>> 8) & 255;
  out[total - 5] = hi & 255;
  out[total - 4] = (lo >>> 24) & 255;
  out[total - 3] = (lo >>> 16) & 255;
  out[total - 2] = (lo >>> 8) & 255;
  out[total - 1] = lo & 255;
  return out;
}

function rotl(x: number, n: number): number {
  return (x << n) | (x >>> (32 - n));
}

function rotr(x: number, n: number): number {
  return (x >>> n) | (x << (32 - n));
}

function storeWords(words: number[] | Int32Array, count: number): Uint8Array {
  const out = new Uint8Array(count * 4);
  for (let i = 0; i < count; i++) {
    out[i * 4] = (words[i] >>> 24) & 255;
    out[i * 4 + 1] = (words[i] >>> 16) & 255;
    out[i * 4 + 2] = (words[i] >>> 8) & 255;
    out[i * 4 + 3] = words[i] & 255;
  }
  return out;
}

export function sha1(data: Uint8Array): Uint8Array {
  const m = pad(data, 64);
  const h = new Int32Array([0x67452301, 0xefcdab89, 0x98badcfe, 0x10325476, 0xc3d2e1f0]);
  const w = new Int32Array(80);
  for (let off = 0; off < m.length; off += 64) {
    for (let i = 0; i < 16; i++) {
      const o = off + i * 4;
      w[i] = (m[o] << 24) | (m[o + 1] << 16) | (m[o + 2] << 8) | m[o + 3];
    }
    for (let i = 16; i < 80; i++) {
      w[i] = rotl(w[i - 3] ^ w[i - 8] ^ w[i - 14] ^ w[i - 16], 1);
    }
    let a = h[0];
    let b = h[1];
    let c = h[2];
    let d = h[3];
    let e = h[4];
    for (let i = 0; i < 80; i++) {
      let f: number;
      let k: number;
      if (i < 20) {
        f = (b & c) | (~b & d);
        k = 0x5a827999;
      } else if (i < 40) {
        f = b ^ c ^ d;
        k = 0x6ed9eba1;
      } else if (i < 60) {
        f = (b & c) | (b & d) | (c & d);
        k = 0x8f1bbcdc;
      } else {
        f = b ^ c ^ d;
        k = 0xca62c1d6;
      }
      const t = (rotl(a, 5) + f + e + k + w[i]) | 0;
      e = d;
      d = c;
      c = rotl(b, 30);
      b = a;
      a = t;
    }
    h[0] = (h[0] + a) | 0;
    h[1] = (h[1] + b) | 0;
    h[2] = (h[2] + c) | 0;
    h[3] = (h[3] + d) | 0;
    h[4] = (h[4] + e) | 0;
  }
  return storeWords(h, 5);
}

export function sha256(data: Uint8Array): Uint8Array {
  const m = pad(data, 64);
  const h = new Int32Array(SHA256_H);
  const w = new Int32Array(64);
  for (let off = 0; off < m.length; off += 64) {
    for (let i = 0; i < 16; i++) {
      const o = off + i * 4;
      w[i] = (m[o] << 24) | (m[o + 1] << 16) | (m[o + 2] << 8) | m[o + 3];
    }
    for (let i = 16; i < 64; i++) {
      const x = w[i - 15];
      const y = w[i - 2];
      const s0 = rotr(x, 7) ^ rotr(x, 18) ^ (x >>> 3);
      const s1 = rotr(y, 17) ^ rotr(y, 19) ^ (y >>> 10);
      w[i] = (w[i - 16] + s0 + w[i - 7] + s1) | 0;
    }
    let a = h[0];
    let b = h[1];
    let c = h[2];
    let d = h[3];
    let e = h[4];
    let f = h[5];
    let g = h[6];
    let hh = h[7];
    for (let i = 0; i < 64; i++) {
      const s1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25);
      const ch = (e & f) ^ (~e & g);
      const t1 = (hh + s1 + ch + SHA256_K[i] + w[i]) | 0;
      const s0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22);
      const maj = (a & b) ^ (a & c) ^ (b & c);
      const t2 = (s0 + maj) | 0;
      hh = g;
      g = f;
      f = e;
      e = (d + t1) | 0;
      d = c;
      c = b;
      b = a;
      a = (t1 + t2) | 0;
    }
    h[0] = (h[0] + a) | 0;
    h[1] = (h[1] + b) | 0;
    h[2] = (h[2] + c) | 0;
    h[3] = (h[3] + d) | 0;
    h[4] = (h[4] + e) | 0;
    h[5] = (h[5] + f) | 0;
    h[6] = (h[6] + g) | 0;
    h[7] = (h[7] + hh) | 0;
  }
  return storeWords(h, 8);
}

// 64-bit rotate/shift on (hi, lo) pairs. Callers never use n == 32 or n == 0.
function rotrHi(h: number, l: number, n: number): number {
  return n < 32 ? (h >>> n) | (l << (32 - n)) : (l >>> (n - 32)) | (h << (64 - n));
}

function rotrLo(h: number, l: number, n: number): number {
  return n < 32 ? (l >>> n) | (h << (32 - n)) : (h >>> (n - 32)) | (l << (64 - n));
}

export function sha512(data: Uint8Array): Uint8Array {
  const m = pad(data, 128);
  const h = new Int32Array(SHA512_H);
  const w = new Int32Array(160);
  for (let off = 0; off < m.length; off += 128) {
    for (let i = 0; i < 32; i++) {
      const o = off + i * 4;
      w[i] = (m[o] << 24) | (m[o + 1] << 16) | (m[o + 2] << 8) | m[o + 3];
    }
    for (let i = 16; i < 80; i++) {
      const xh = w[(i - 15) * 2];
      const xl = w[(i - 15) * 2 + 1];
      const yh = w[(i - 2) * 2];
      const yl = w[(i - 2) * 2 + 1];
      const s0h = rotrHi(xh, xl, 1) ^ rotrHi(xh, xl, 8) ^ (xh >>> 7);
      const s0l = rotrLo(xh, xl, 1) ^ rotrLo(xh, xl, 8) ^ ((xl >>> 7) | (xh << 25));
      const s1h = rotrHi(yh, yl, 19) ^ rotrHi(yh, yl, 61) ^ (yh >>> 6);
      const s1l = rotrLo(yh, yl, 19) ^ rotrLo(yh, yl, 61) ^ ((yl >>> 6) | (yh << 26));
      const lo = (w[(i - 16) * 2 + 1] >>> 0) + (s0l >>> 0) + (w[(i - 7) * 2 + 1] >>> 0) + (s1l >>> 0);
      const hi = (w[(i - 16) * 2] >>> 0) + (s0h >>> 0) + (w[(i - 7) * 2] >>> 0) + (s1h >>> 0) + Math.floor(lo / 4294967296);
      w[i * 2] = hi | 0;
      w[i * 2 + 1] = lo | 0;
    }
    let ah = h[0], al = h[1], bh = h[2], bl = h[3], ch = h[4], cl = h[5], dh = h[6], dl = h[7];
    let eh = h[8], el = h[9], fh = h[10], fl = h[11], gh = h[12], gl = h[13], hh = h[14], hl = h[15];
    for (let i = 0; i < 80; i++) {
      const s1h = rotrHi(eh, el, 14) ^ rotrHi(eh, el, 18) ^ rotrHi(eh, el, 41);
      const s1l = rotrLo(eh, el, 14) ^ rotrLo(eh, el, 18) ^ rotrLo(eh, el, 41);
      const chh = (eh & fh) ^ (~eh & gh);
      const chl = (el & fl) ^ (~el & gl);
      const t1lo = (hl >>> 0) + (s1l >>> 0) + (chl >>> 0) + (SHA512_K[i * 2 + 1] >>> 0) + (w[i * 2 + 1] >>> 0);
      const t1hi = (hh >>> 0) + (s1h >>> 0) + (chh >>> 0) + (SHA512_K[i * 2] >>> 0) + (w[i * 2] >>> 0) + Math.floor(t1lo / 4294967296);
      const s0h = rotrHi(ah, al, 28) ^ rotrHi(ah, al, 34) ^ rotrHi(ah, al, 39);
      const s0l = rotrLo(ah, al, 28) ^ rotrLo(ah, al, 34) ^ rotrLo(ah, al, 39);
      const majh = (ah & bh) ^ (ah & ch) ^ (bh & ch);
      const majl = (al & bl) ^ (al & cl) ^ (bl & cl);
      const t2lo = (s0l >>> 0) + (majl >>> 0);
      const t2hi = (s0h >>> 0) + (majh >>> 0) + Math.floor(t2lo / 4294967296);
      hh = gh;
      hl = gl;
      gh = fh;
      gl = fl;
      fh = eh;
      fl = el;
      const elo = (dl >>> 0) + (t1lo >>> 0);
      eh = ((dh >>> 0) + (t1hi >>> 0) + Math.floor(elo / 4294967296)) | 0;
      el = elo | 0;
      dh = ch;
      dl = cl;
      ch = bh;
      cl = bl;
      bh = ah;
      bl = al;
      const alo = (t1lo >>> 0) + (t2lo >>> 0);
      ah = ((t1hi >>> 0) + (t2hi >>> 0) + Math.floor(alo / 4294967296)) | 0;
      al = alo | 0;
    }
    const vars = [ah, al, bh, bl, ch, cl, dh, dl, eh, el, fh, fl, gh, gl, hh, hl];
    for (let i = 0; i < 16; i += 2) {
      const lo = (h[i + 1] >>> 0) + (vars[i + 1] >>> 0);
      h[i] = ((h[i] >>> 0) + (vars[i] >>> 0) + Math.floor(lo / 4294967296)) | 0;
      h[i + 1] = lo | 0;
    }
  }
  return storeWords(h, 16);
}

export function hash(name: HashName, data: Uint8Array): Uint8Array {
  return name === 'SHA1' ? sha1(data) : name === 'SHA256' ? sha256(data) : sha512(data);
}

export function hashBlockSize(name: HashName): number {
  return name === 'SHA512' ? 128 : 64;
}

export function hmac(name: HashName, key: Uint8Array, data: Uint8Array): Uint8Array {
  const block = hashBlockSize(name);
  let k = key.length > block ? hash(name, key) : key;
  const padded = new Uint8Array(block);
  padded.set(k);
  const inner = new Uint8Array(block);
  const outer = new Uint8Array(block);
  for (let i = 0; i < block; i++) {
    inner[i] = padded[i] ^ 0x36;
    outer[i] = padded[i] ^ 0x5c;
  }
  const digest = hash(name, concat(outer, hash(name, concat(inner, data))));
  padded.fill(0);
  inner.fill(0);
  outer.fill(0);
  return digest;
}

/** RFC 5869 HKDF-SHA256; an empty salt means HashLen zero bytes, as the Kotlin implementation does. */
export function hkdfSha256(ikm: Uint8Array, salt: Uint8Array, info: Uint8Array, length: number): Uint8Array {
  ensure(length >= 1 && length <= 255 * 32, 'Invalid HKDF length');
  const prk = hmac('SHA256', salt.length === 0 ? new Uint8Array(32) : salt, ikm);
  const out = new Uint8Array(length);
  let previous = new Uint8Array(0);
  let written = 0;
  for (let counter = 1; written < length; counter++) {
    previous = hmac('SHA256', prk, concat(previous, info, Uint8Array.of(counter)));
    const take = Math.min(previous.length, length - written);
    out.set(previous.subarray(0, take), written);
    written += take;
  }
  prk.fill(0);
  previous.fill(0);
  return out;
}

export function pbkdf2HmacSha256(password: Uint8Array, salt: Uint8Array, iterations: number, length: number): Uint8Array {
  ensure(iterations >= 1 && length >= 1, 'Invalid PBKDF2 parameters');
  const out = new Uint8Array(length);
  const blocks = Math.ceil(length / 32);
  for (let index = 1; index <= blocks; index++) {
    const counter = Uint8Array.of((index >>> 24) & 255, (index >>> 16) & 255, (index >>> 8) & 255, index & 255);
    let u = hmac('SHA256', password, concat(salt, counter));
    const t = Uint8Array.from(u);
    for (let i = 1; i < iterations; i++) {
      u = hmac('SHA256', password, u);
      for (let j = 0; j < t.length; j++) {
        t[j] ^= u[j];
      }
    }
    const offset = (index - 1) * 32;
    out.set(t.subarray(0, Math.min(32, length - offset)), offset);
  }
  return out;
}
