// XALE v1 authenticated binary envelope. Byte-for-byte the format of core/crypto Envelope.kt:
//   "XALE" | version=1 | mode (0 raw key, 1 scrypt password) | cost u32be | salt[16] | nonce[12] | len u32be
//   then AES-256-GCM(ciphertext||tag) with AAD = header || UTF-8(context).
import type { CryptoProvider } from './provider';
import { concat, ensure, readU32be, u32be, utf8Encode, XallorError, zeroize } from '../util/bytes';

export class EnvelopeError extends XallorError {
  constructor() {
    super('Invalid encrypted data or credentials');
    this.name = 'EnvelopeError';
  }
}

export const MAX_PLAINTEXT = 8 * 1024 * 1024;
const HEADER_SIZE = 4 + 1 + 1 + 4 + 16 + 12 + 4;
const SCRYPT_N = 32768;
const MAGIC = Uint8Array.of(0x58, 0x41, 0x4c, 0x45); // "XALE"

interface Header {
  salt: Uint8Array;
  nonce: Uint8Array;
  cost: number;
}

function checkContext(context: string): Uint8Array {
  ensure(context.length >= 1 && context.length <= 512, 'Invalid encryption context');
  return utf8Encode(context);
}

/** Exported for the vector tests only; production code paths always draw a fresh random nonce. */
export function sealInternal(
  crypto: CryptoProvider,
  plaintext: Uint8Array,
  key: Uint8Array,
  context: string,
  mode: number,
  cost: number,
  salt: Uint8Array,
  nonce: Uint8Array,
): Uint8Array {
  ensure(plaintext.length <= MAX_PLAINTEXT, 'Data exceeds limit');
  const header = concat(MAGIC, Uint8Array.of(1, mode), u32be(cost), salt, nonce, u32be(plaintext.length + 16));
  const aad = concat(header, checkContext(context));
  return concat(header, crypto.aesGcmSeal(key, nonce, aad, plaintext));
}

function parse(envelope: Uint8Array, expectedMode: number): Header {
  if (envelope.length < HEADER_SIZE + 16 || envelope.length > HEADER_SIZE + MAX_PLAINTEXT + 16) {
    throw new EnvelopeError();
  }
  for (let i = 0; i < 4; i++) {
    if (envelope[i] !== MAGIC[i]) {
      throw new EnvelopeError();
    }
  }
  if (envelope[4] !== 1 || envelope[5] !== expectedMode) {
    throw new EnvelopeError();
  }
  const cost = readU32be(envelope, 6);
  if ((expectedMode === 0 && cost !== 0) || (expectedMode === 1 && cost !== SCRYPT_N)) {
    throw new EnvelopeError();
  }
  const salt = envelope.slice(10, 26);
  const nonce = envelope.slice(26, 38);
  if (expectedMode === 0 && salt.some((b: number) => b !== 0)) {
    throw new EnvelopeError();
  }
  if (readU32be(envelope, 38) !== envelope.length - HEADER_SIZE) {
    throw new EnvelopeError();
  }
  return { salt, nonce, cost };
}

function decrypt(crypto: CryptoProvider, envelope: Uint8Array, header: Header, key: Uint8Array, context: string): Uint8Array {
  try {
    // As in the JVM implementation, an invalid context on open is reported like any other failure.
    const aad = concat(envelope.subarray(0, HEADER_SIZE), checkContext(context));
    return crypto.aesGcmOpen(key, header.nonce, aad, envelope.subarray(HEADER_SIZE));
  } catch (_) {
    throw new EnvelopeError();
  }
}

export function randomKey(crypto: CryptoProvider): Uint8Array {
  return crypto.randomBytes(32);
}

export function seal(crypto: CryptoProvider, plaintext: Uint8Array, key: Uint8Array, context: string): Uint8Array {
  ensure(key.length === 32, 'Invalid key size');
  return sealInternal(crypto, plaintext, key, context, 0, 0, new Uint8Array(16), crypto.randomBytes(12));
}

export function open(crypto: CryptoProvider, envelope: Uint8Array, key: Uint8Array, context: string): Uint8Array {
  ensure(key.length === 32, 'Invalid key size');
  const header = parse(envelope, 0);
  return decrypt(crypto, envelope, header, key, context);
}

function passwordKey(crypto: CryptoProvider, password: string, salt: Uint8Array, cost: number): Uint8Array {
  const bytes = utf8Encode(password);
  try {
    return crypto.scrypt(bytes, salt, cost, 8, 1, 32);
  } finally {
    zeroize(bytes);
  }
}

export function sealWithPassword(crypto: CryptoProvider, plaintext: Uint8Array, password: string, context: string): Uint8Array {
  ensure(password.length >= 12 && password.length <= 1024, 'Password must contain 12 to 1024 characters');
  const salt = crypto.randomBytes(16);
  const key = passwordKey(crypto, password, salt, SCRYPT_N);
  try {
    return sealInternal(crypto, plaintext, key, context, 1, SCRYPT_N, salt, crypto.randomBytes(12));
  } finally {
    zeroize(key);
  }
}

export function openWithPassword(crypto: CryptoProvider, envelope: Uint8Array, password: string, context: string): Uint8Array {
  if (password.length < 1 || password.length > 1024) {
    throw new EnvelopeError();
  }
  // Parse and bound the parameters before any expensive KDF allocation.
  const header = parse(envelope, 1);
  const key = passwordKey(crypto, password, header.salt, header.cost);
  try {
    return decrypt(crypto, envelope, header, key, context);
  } finally {
    zeroize(key);
  }
}
