// Portable byte helpers. No platform APIs: this file must run unchanged in ArkTS and in Node (vector tests).

export class XallorError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'XallorError';
  }
}

export function ensure(condition: boolean, message: string): void {
  if (!condition) {
    throw new XallorError(message);
  }
}

const HEX = '0123456789abcdef';

export function bytesToHex(bytes: Uint8Array): string {
  let out = '';
  for (let i = 0; i < bytes.length; i++) {
    out += HEX.charAt(bytes[i] >>> 4) + HEX.charAt(bytes[i] & 15);
  }
  return out;
}

export function hexToBytes(hex: string): Uint8Array {
  ensure(hex.length % 2 === 0, 'Invalid hex length');
  const out = new Uint8Array(hex.length / 2);
  for (let i = 0; i < out.length; i++) {
    const hi = HEX.indexOf(hex.charAt(i * 2).toLowerCase());
    const lo = HEX.indexOf(hex.charAt(i * 2 + 1).toLowerCase());
    ensure(hi >= 0 && lo >= 0, 'Invalid hex digit');
    out[i] = (hi << 4) | lo;
  }
  return out;
}

export function concat(...parts: Uint8Array[]): Uint8Array {
  let length = 0;
  for (const part of parts) {
    length += part.length;
  }
  const out = new Uint8Array(length);
  let offset = 0;
  for (const part of parts) {
    out.set(part, offset);
    offset += part.length;
  }
  return out;
}

export function zeroize(bytes: Uint8Array): void {
  bytes.fill(0);
}

/** Constant-time for equal lengths; length itself is not secret in every use here. */
export function constantTimeEqual(a: Uint8Array, b: Uint8Array): boolean {
  if (a.length !== b.length) {
    return false;
  }
  let diff = 0;
  for (let i = 0; i < a.length; i++) {
    diff |= a[i] ^ b[i];
  }
  return diff === 0;
}

/**
 * Strict UTF-8: lone surrogates are rejected (the Android implementation uses a
 * throwing encoder), never replaced with U+FFFD.
 */
export function utf8Encode(text: string): Uint8Array {
  const out: number[] = [];
  for (let i = 0; i < text.length; i++) {
    let code = text.charCodeAt(i);
    if (code >= 0xd800 && code <= 0xdbff) {
      const next = i + 1 < text.length ? text.charCodeAt(i + 1) : 0;
      ensure(next >= 0xdc00 && next <= 0xdfff, 'Invalid text encoding');
      code = 0x10000 + ((code - 0xd800) << 10) + (next - 0xdc00);
      i++;
    } else {
      ensure(!(code >= 0xdc00 && code <= 0xdfff), 'Invalid text encoding');
    }
    if (code < 0x80) {
      out.push(code);
    } else if (code < 0x800) {
      out.push(0xc0 | (code >> 6), 0x80 | (code & 63));
    } else if (code < 0x10000) {
      out.push(0xe0 | (code >> 12), 0x80 | ((code >> 6) & 63), 0x80 | (code & 63));
    } else {
      out.push(0xf0 | (code >> 18), 0x80 | ((code >> 12) & 63), 0x80 | ((code >> 6) & 63), 0x80 | (code & 63));
    }
  }
  return Uint8Array.from(out);
}

/** Strict UTF-8 decode: rejects malformed, overlong, surrogate and out-of-range sequences. */
export function utf8Decode(bytes: Uint8Array): string {
  let out = '';
  let i = 0;
  while (i < bytes.length) {
    const b = bytes[i];
    let code: number;
    let extra: number;
    let min: number;
    if (b < 0x80) {
      code = b;
      extra = 0;
      min = 0;
    } else if (b >= 0xc2 && b <= 0xdf) {
      code = b & 0x1f;
      extra = 1;
      min = 0x80;
    } else if (b >= 0xe0 && b <= 0xef) {
      code = b & 0x0f;
      extra = 2;
      min = 0x800;
    } else if (b >= 0xf0 && b <= 0xf4) {
      code = b & 0x07;
      extra = 3;
      min = 0x10000;
    } else {
      throw new XallorError('Invalid text encoding');
    }
    ensure(i + extra < bytes.length || extra === 0, 'Invalid text encoding');
    for (let k = 1; k <= extra; k++) {
      const c = bytes[i + k];
      ensure((c & 0xc0) === 0x80, 'Invalid text encoding');
      code = (code << 6) | (c & 0x3f);
    }
    ensure(code >= min && code <= 0x10ffff && !(code >= 0xd800 && code <= 0xdfff), 'Invalid text encoding');
    if (code >= 0x10000) {
      const v = code - 0x10000;
      out += String.fromCharCode(0xd800 + (v >> 10), 0xdc00 + (v & 0x3ff));
    } else {
      out += String.fromCharCode(code);
    }
    i += extra + 1;
  }
  return out;
}

const B64URL = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_';

/** RFC 4648 §5 without padding (matches `WireBytes.encode`). */
export function base64UrlEncode(bytes: Uint8Array): string {
  let out = '';
  let i = 0;
  for (; i + 2 < bytes.length; i += 3) {
    const n = (bytes[i] << 16) | (bytes[i + 1] << 8) | bytes[i + 2];
    out += B64URL.charAt(n >>> 18) + B64URL.charAt((n >>> 12) & 63) + B64URL.charAt((n >>> 6) & 63) + B64URL.charAt(n & 63);
  }
  const rest = bytes.length - i;
  if (rest === 1) {
    const n = bytes[i] << 16;
    out += B64URL.charAt(n >>> 18) + B64URL.charAt((n >>> 12) & 63);
  } else if (rest === 2) {
    const n = (bytes[i] << 16) | (bytes[i + 1] << 8);
    out += B64URL.charAt(n >>> 18) + B64URL.charAt((n >>> 12) & 63) + B64URL.charAt((n >>> 6) & 63);
  }
  return out;
}

/**
 * Canonical decode with a fixed expected size (matches `WireBytes.decode`): exact length,
 * URL-safe alphabet only, no padding, and zero trailing bits.
 */
export function base64UrlDecode(value: string, expectedSize: number): Uint8Array {
  ensure(expectedSize >= 1, 'Invalid binary size');
  ensure(value.length === Math.floor((expectedSize * 8 + 5) / 6), 'Invalid binary value');
  const out = new Uint8Array(expectedSize);
  let buffer = 0;
  let bits = 0;
  let index = 0;
  for (let i = 0; i < value.length; i++) {
    const n = B64URL.indexOf(value.charAt(i));
    ensure(n >= 0, 'Invalid binary value');
    buffer = (buffer << 6) | n;
    bits += 6;
    if (bits >= 8) {
      bits -= 8;
      out[index++] = (buffer >>> bits) & 255;
      buffer &= (1 << bits) - 1;
    }
  }
  ensure(index === expectedSize && buffer === 0, 'Invalid binary value');
  return out;
}

/** Variable-length variant used for sync payloads. Same canonical rules, size derived from text. */
export function base64UrlDecodeAny(value: string): Uint8Array {
  const rem = value.length % 4;
  ensure(rem !== 1, 'Invalid binary value');
  const size = Math.floor((value.length * 6) / 8);
  return base64UrlDecode(value, size);
}

export function u32be(value: number): Uint8Array {
  return Uint8Array.of((value >>> 24) & 255, (value >>> 16) & 255, (value >>> 8) & 255, value & 255);
}

export function u32le(value: number): Uint8Array {
  return Uint8Array.of(value & 255, (value >>> 8) & 255, (value >>> 16) & 255, (value >>> 24) & 255);
}

export function readU32be(bytes: Uint8Array, offset: number): number {
  return ((bytes[offset] << 24) | (bytes[offset + 1] << 16) | (bytes[offset + 2] << 8) | bytes[offset + 3]) >>> 0;
}
