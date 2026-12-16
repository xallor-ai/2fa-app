// Portable Argon2id v1.3 (RFC 9106), no secret/associated data. Pure 32-bit integer arithmetic.
// The account profile is fixed at m=65536 KiB, t=3, p=1 (docs/account-key-protocol.md); other
// parameters exist only so the implementation can be cross-checked against other libraries.
// Performance note: this is a correctness reference. A shipping client should prefer a native
// KDF when the platform offers one and keep this as the verified fallback.
import { blake2b } from './blake2b';
import { concat, ensure, u32le } from '../util/bytes';

const TWO32 = 4294967296;
const BLOCK_WORDS = 256; // 1024 bytes as 32-bit words (lo, hi per 64-bit word)

/** High 32 bits of an unsigned 32x32 product, exact. */
function mulHi(a: number, b: number): number {
  const a0 = a & 0xffff;
  const a1 = (a >>> 16) & 0xffff;
  const b0 = b & 0xffff;
  const b1 = (b >>> 16) & 0xffff;
  const low = a0 * b0;
  const mid1 = a1 * b0;
  const mid2 = a0 * b1;
  const high = a1 * b1;
  const carry = (low >>> 16) + (mid1 & 0xffff) + (mid2 & 0xffff);
  return (high + Math.floor(mid1 / 65536) + Math.floor(mid2 / 65536) + (carry >>> 16)) >>> 0;
}

/** Argon2 G: like BLAKE2b's but with the extra 2*lo(a)*lo(b) term. Indices are 32-bit word offsets. */
function gb(v: Int32Array, a: number, b: number, c: number, d: number): void {
  let al = v[a], ah = v[a + 1], bl = v[b], bh = v[b + 1];
  let cl = v[c], ch = v[c + 1], dl = v[d], dh = v[d + 1];
  let ph = mulHi(al >>> 0, bl >>> 0);
  let pl = Math.imul(al, bl);
  let ml = pl << 1;
  let mh = (ph << 1) | (pl >>> 31);
  let lo = (al >>> 0) + (bl >>> 0) + (ml >>> 0);
  let hi = (ah >>> 0) + (bh >>> 0) + (mh >>> 0) + Math.floor(lo / TWO32);
  al = lo | 0;
  ah = hi | 0;
  let tl = dl ^ al;
  let th = dh ^ ah;
  dl = th;
  dh = tl;

  ph = mulHi(cl >>> 0, dl >>> 0);
  pl = Math.imul(cl, dl);
  ml = pl << 1;
  mh = (ph << 1) | (pl >>> 31);
  lo = (cl >>> 0) + (dl >>> 0) + (ml >>> 0);
  hi = (ch >>> 0) + (dh >>> 0) + (mh >>> 0) + Math.floor(lo / TWO32);
  cl = lo | 0;
  ch = hi | 0;
  tl = bl ^ cl;
  th = bh ^ ch;
  bl = (tl >>> 24) | (th << 8);
  bh = (th >>> 24) | (tl << 8);

  ph = mulHi(al >>> 0, bl >>> 0);
  pl = Math.imul(al, bl);
  ml = pl << 1;
  mh = (ph << 1) | (pl >>> 31);
  lo = (al >>> 0) + (bl >>> 0) + (ml >>> 0);
  hi = (ah >>> 0) + (bh >>> 0) + (mh >>> 0) + Math.floor(lo / TWO32);
  al = lo | 0;
  ah = hi | 0;
  tl = dl ^ al;
  th = dh ^ ah;
  dl = (tl >>> 16) | (th << 16);
  dh = (th >>> 16) | (tl << 16);

  ph = mulHi(cl >>> 0, dl >>> 0);
  pl = Math.imul(cl, dl);
  ml = pl << 1;
  mh = (ph << 1) | (pl >>> 31);
  lo = (cl >>> 0) + (dl >>> 0) + (ml >>> 0);
  hi = (ch >>> 0) + (dh >>> 0) + (mh >>> 0) + Math.floor(lo / TWO32);
  cl = lo | 0;
  ch = hi | 0;
  tl = bl ^ cl;
  th = bh ^ ch;
  bl = (tl << 1) | (th >>> 31);
  bh = (th << 1) | (tl >>> 31);

  v[a] = al; v[a + 1] = ah; v[b] = bl; v[b + 1] = bh;
  v[c] = cl; v[c + 1] = ch; v[d] = dl; v[d + 1] = dh;
}

/** Blake2 round P over 16 64-bit words addressed by 32-bit word offsets. */
function permute(v: Int32Array, i0: number, i1: number, i2: number, i3: number, i4: number, i5: number, i6: number, i7: number,
  i8: number, i9: number, i10: number, i11: number, i12: number, i13: number, i14: number, i15: number): void {
  gb(v, i0, i4, i8, i12);
  gb(v, i1, i5, i9, i13);
  gb(v, i2, i6, i10, i14);
  gb(v, i3, i7, i11, i15);
  gb(v, i0, i5, i10, i15);
  gb(v, i1, i6, i11, i12);
  gb(v, i2, i7, i8, i13);
  gb(v, i3, i4, i9, i14);
}

/** next = (prev ^ ref) permuted, xored with (prev ^ ref) [and the old next on later passes]. */
// Module-level scratch: JS/ArkTS run this synchronously on one thread, so reuse is safe and
// avoids ~200k allocations per account KDF. Cleared after each derivation.
const WORK_R = new Int32Array(BLOCK_WORDS);
const WORK_TMP = new Int32Array(BLOCK_WORDS);

function fillBlock(memory: Int32Array, prev: number, ref: number, next: number, withXor: boolean): void {
  const r = WORK_R;
  const tmp = WORK_TMP;
  for (let i = 0; i < BLOCK_WORDS; i++) {
    r[i] = memory[ref + i] ^ memory[prev + i];
    tmp[i] = withXor ? r[i] ^ memory[next + i] : r[i];
  }
  for (let i = 0; i < 8; i++) {
    const o = i * 32;
    permute(r, o, o + 2, o + 4, o + 6, o + 8, o + 10, o + 12, o + 14, o + 16, o + 18, o + 20, o + 22, o + 24, o + 26, o + 28, o + 30);
  }
  for (let i = 0; i < 8; i++) {
    const o = i * 4;
    permute(r, o, o + 2, o + 32, o + 34, o + 64, o + 66, o + 96, o + 98, o + 128, o + 130, o + 160, o + 162, o + 192, o + 194, o + 224, o + 226);
  }
  for (let i = 0; i < BLOCK_WORDS; i++) {
    memory[next + i] = tmp[i] ^ r[i];
  }
}

function blockFromBytes(bytes: Uint8Array, out: Int32Array, offset: number): void {
  for (let i = 0; i < BLOCK_WORDS; i++) {
    out[offset + i] = bytes[i * 4] | (bytes[i * 4 + 1] << 8) | (bytes[i * 4 + 2] << 16) | (bytes[i * 4 + 3] << 24);
  }
}

/** Variable-length hash H' from RFC 9106 section 3.3. */
export function argon2HPrime(length: number, input: Uint8Array): Uint8Array {
  const header = u32le(length);
  if (length <= 64) {
    return blake2b(concat(header, input), length);
  }
  const out = new Uint8Array(length);
  let v = blake2b(concat(header, input), 64);
  out.set(v.subarray(0, 32), 0);
  let written = 32;
  while (length - written > 64) {
    v = blake2b(v, 64);
    out.set(v.subarray(0, 32), written);
    written += 32;
  }
  v = blake2b(v, length - written);
  out.set(v, written);
  return out;
}

export function argon2id(
  password: Uint8Array,
  salt: Uint8Array,
  memoryKiB: number,
  iterations: number,
  parallelism: number,
  outLength: number,
): Uint8Array {
  ensure(parallelism >= 1 && parallelism <= 255 && iterations >= 1 && salt.length >= 8 && outLength >= 4, 'Invalid Argon2 parameters');
  ensure(memoryKiB >= 8 * parallelism && memoryKiB <= 1048576, 'Invalid Argon2 memory');
  const lanes = parallelism;
  const memoryBlocks = Math.floor(memoryKiB / (4 * lanes)) * (4 * lanes);
  const laneLength = memoryBlocks / lanes;
  const segmentLength = laneLength / 4;
  const h0 = blake2b(
    concat(
      u32le(lanes), u32le(outLength), u32le(memoryKiB), u32le(iterations), u32le(0x13), u32le(2),
      u32le(password.length), password, u32le(salt.length), salt, u32le(0), u32le(0),
    ),
    64,
  );
  const memory = new Int32Array(memoryBlocks * BLOCK_WORDS);
  for (let lane = 0; lane < lanes; lane++) {
    for (let column = 0; column < 2; column++) {
      const seed = concat(h0, u32le(column), u32le(lane));
      blockFromBytes(argon2HPrime(1024, seed), memory, (lane * laneLength + column) * BLOCK_WORDS);
    }
  }
  const zero = new Int32Array(BLOCK_WORDS);
  const addressBlock = new Int32Array(BLOCK_WORDS);
  const inputBlock = new Int32Array(BLOCK_WORDS);
  // Three-block scratch memory [prev | ref | next] for the standalone compression G(prev, ref).
  const scratch = new Int32Array(BLOCK_WORDS * 3);

  const compressStandalone = (prev: Int32Array, ref: Int32Array, out: Int32Array): void => {
    scratch.set(prev, 0);
    scratch.set(ref, BLOCK_WORDS);
    fillBlock(scratch, 0, BLOCK_WORDS, BLOCK_WORDS * 2, false);
    out.set(scratch.subarray(BLOCK_WORDS * 2, BLOCK_WORDS * 3));
  };

  // Data-independent addressing: address = G(0, G(0, Z)), Z carrying an incrementing counter.
  const nextAddresses = (): void => {
    inputBlock[12] = (inputBlock[12] + 1) | 0; // u64 word 6, low half; a segment never exceeds 2^31 blocks
    compressStandalone(zero, inputBlock, addressBlock);
    compressStandalone(zero, addressBlock, addressBlock);
  };

  for (let pass = 0; pass < iterations; pass++) {
    for (let slice = 0; slice < 4; slice++) {
      for (let lane = 0; lane < lanes; lane++) {
        const independent = pass === 0 && slice < 2;
        if (independent) {
          inputBlock.fill(0);
          inputBlock[0] = pass;
          inputBlock[2] = lane;
          inputBlock[4] = slice;
          inputBlock[6] = memoryBlocks;
          inputBlock[8] = iterations;
          inputBlock[10] = 2; // Argon2id
        }
        let start = 0;
        if (pass === 0 && slice === 0) {
          start = 2;
          if (independent) {
            nextAddresses();
          }
        }
        let current = lane * laneLength + slice * segmentLength + start;
        let previous = current % laneLength === 0 ? lane * laneLength + laneLength - 1 : current - 1;
        for (let index = start; index < segmentLength; index++, current++, previous++) {
          if (current % laneLength === 1) {
            previous = current - 1;
          }
          let randLow: number;
          let randHigh: number;
          if (independent) {
            if (index % 128 === 0) {
              nextAddresses();
            }
            randLow = addressBlock[(index % 128) * 2] >>> 0;
            randHigh = addressBlock[(index % 128) * 2 + 1] >>> 0;
          } else {
            randLow = memory[previous * BLOCK_WORDS] >>> 0;
            randHigh = memory[previous * BLOCK_WORDS + 1] >>> 0;
          }
          let refLane = randHigh % lanes;
          if (pass === 0 && slice === 0) {
            refLane = lane;
          }
          const sameLane = refLane === lane;
          let areaSize: number;
          if (pass === 0) {
            if (slice === 0) {
              areaSize = index - 1;
            } else if (sameLane) {
              areaSize = slice * segmentLength + index - 1;
            } else {
              areaSize = slice * segmentLength + (index === 0 ? -1 : 0);
            }
          } else if (sameLane) {
            areaSize = laneLength - segmentLength + index - 1;
          } else {
            areaSize = laneLength - segmentLength + (index === 0 ? -1 : 0);
          }
          let relative = mulHi(randLow, randLow);
          relative = areaSize - 1 - mulHi(areaSize, relative);
          const startPosition = pass === 0 ? 0 : slice === 3 ? 0 : (slice + 1) * segmentLength;
          const refIndex = (startPosition + relative) % laneLength;
          fillBlock(
            memory,
            previous * BLOCK_WORDS,
            (refLane * laneLength + refIndex) * BLOCK_WORDS,
            current * BLOCK_WORDS,
            pass !== 0,
          );
        }
      }
    }
  }
  const finalBlock = new Int32Array(BLOCK_WORDS);
  for (let lane = 0; lane < lanes; lane++) {
    const offset = (lane * laneLength + laneLength - 1) * BLOCK_WORDS;
    for (let i = 0; i < BLOCK_WORDS; i++) {
      finalBlock[i] ^= memory[offset + i];
    }
  }
  const bytes = new Uint8Array(1024);
  for (let i = 0; i < BLOCK_WORDS; i++) {
    bytes[i * 4] = finalBlock[i] & 255;
    bytes[i * 4 + 1] = (finalBlock[i] >>> 8) & 255;
    bytes[i * 4 + 2] = (finalBlock[i] >>> 16) & 255;
    bytes[i * 4 + 3] = (finalBlock[i] >>> 24) & 255;
  }
  const tag = argon2HPrime(outLength, bytes);
  memory.fill(0);
  WORK_R.fill(0);
  WORK_TMP.fill(0);
  scratch.fill(0);
  bytes.fill(0);
  finalBlock.fill(0);
  return tag;
}
