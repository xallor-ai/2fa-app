// CryptoEngine port (docs/client-sdk-contract.md). The portable implementation is the reference
// the Golden Vectors exercise; a platform may substitute faster primitives (HarmonyOS
// cryptoFramework) as long as it passes the very same vectors.
import { aesGcmOpen, aesGcmSeal } from './aes-gcm';
import { argon2id } from './argon2';
import { scrypt } from './scrypt';
import type { HashName } from './sha';
import { hkdfSha256, hmac } from './sha';

export interface CryptoProvider {
  /** Cryptographically secure random bytes (CSPRNG). Must never fall back to Math.random. */
  randomBytes(length: number): Uint8Array;
  hmac(name: HashName, key: Uint8Array, data: Uint8Array): Uint8Array;
  hkdfSha256(ikm: Uint8Array, salt: Uint8Array, info: Uint8Array, length: number): Uint8Array;
  /** Returns ciphertext || 16-byte tag. */
  aesGcmSeal(key: Uint8Array, nonce: Uint8Array, aad: Uint8Array, plaintext: Uint8Array): Uint8Array;
  /** Input is ciphertext || tag. Throws on authentication failure. */
  aesGcmOpen(key: Uint8Array, nonce: Uint8Array, aad: Uint8Array, sealed: Uint8Array): Uint8Array;
  scrypt(password: Uint8Array, salt: Uint8Array, n: number, r: number, p: number, length: number): Uint8Array;
  argon2id(password: Uint8Array, salt: Uint8Array, memoryKiB: number, iterations: number, parallelism: number, length: number): Uint8Array;
}

export type RandomSource = (length: number) => Uint8Array;

/** Pure-TypeScript provider. Only the entropy source is injected (it is inherently platform-specific). */
export function createPortableCrypto(random: RandomSource): CryptoProvider {
  return {
    randomBytes: (length: number): Uint8Array => random(length),
    hmac: hmac,
    hkdfSha256: hkdfSha256,
    aesGcmSeal: aesGcmSeal,
    aesGcmOpen: aesGcmOpen,
    scrypt: scrypt,
    argon2id: argon2id,
  };
}
