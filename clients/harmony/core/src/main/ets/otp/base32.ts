// Canonical RFC 4648 Base32, accepting lowercase and optional correct padding.
// Behaviour mirrors core/otp Base32.kt (same accept/reject set) so vault documents round-trip.
import { ensure } from '../util/bytes';

const ALPHABET = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';

export function base32Decode(text: string): Uint8Array {
  ensure(text.length > 0 && text.length <= 256, 'Invalid Base32 length');
  const padAt = text.indexOf('=');
  const firstPad = padAt < 0 ? text.length : padAt;
  const body = text.substring(0, firstPad);
  const remainder = body.length % 8;
  ensure(remainder === 0 || remainder === 2 || remainder === 4 || remainder === 5 || remainder === 7, 'Invalid Base32 length');
  if (firstPad !== text.length) {
    const padding = text.substring(firstPad);
    ensure(
      text.length % 8 === 0 && padding.length >= 1 && padding.length <= 6 && padding.split('').every((c) => c === '='),
      'Invalid Base32 padding',
    );
  }
  let buffer = 0;
  let bits = 0;
  const out: number[] = [];
  for (let i = 0; i < body.length; i++) {
    let c = body.charAt(i);
    if (c >= 'a' && c <= 'z') {
      c = c.toUpperCase();
    }
    const n = ALPHABET.indexOf(c);
    ensure(n >= 0, 'Invalid Base32 character');
    buffer = (buffer << 5) | n;
    bits += 5;
    if (bits >= 8) {
      bits -= 8;
      out.push((buffer >>> bits) & 255);
    }
    buffer &= (1 << bits) - 1;
  }
  ensure(buffer === 0, 'Noncanonical Base32 tail');
  return Uint8Array.from(out);
}

export function base32Encode(bytes: Uint8Array): string {
  let buffer = 0;
  let bits = 0;
  let out = '';
  for (let i = 0; i < bytes.length; i++) {
    buffer = (buffer << 8) | bytes[i];
    bits += 8;
    while (bits >= 5) {
      bits -= 5;
      out += ALPHABET.charAt((buffer >>> bits) & 31);
    }
    buffer &= (1 << bits) - 1;
  }
  if (bits > 0) {
    out += ALPHABET.charAt((buffer << (5 - bits)) & 31);
  }
  return out;
}
