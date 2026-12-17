import { cryptoFramework } from '@kit.CryptoArchitectureKit';
import { CryptoProvider, createPortableCrypto } from 'xallor_core';

/** CSPRNG from the platform crypto framework. Never falls back to Math.random. */
export function secureRandomBytes(length: number): Uint8Array {
  if (length < 0 || length > 1024 * 1024) {
    throw new Error('Invalid random length');
  }
  const blob = cryptoFramework.createRandom().generateRandomSync(length);
  if (blob.data.length !== length) {
    throw new Error('Random source failed');
  }
  return blob.data;
}

/**
 * Crypto provider for the main thread. Only the entropy is native; hashing, HMAC, AEAD and the KDFs are the
 * portable implementations that the shared Golden Vectors exercise.
 */
export function createCrypto(): CryptoProvider {
  return createPortableCrypto(secureRandomBytes);
}
