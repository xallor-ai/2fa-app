// Public surface of the portable core. Deliberately does not export sealInternal
// (fixed-nonce sealing exists only for Golden Vector reproduction).
export { XallorError, bytesToHex, hexToBytes, zeroize, constantTimeEqual, utf8Encode, utf8Decode } from './src/main/ets/util/bytes';
export { CryptoProvider, RandomSource, createPortableCrypto } from './src/main/ets/crypto/provider';
export { HashName, hash, hmac, hkdfSha256, sha1, sha256, sha512 } from './src/main/ets/crypto/sha';
export { aesGcmSeal, aesGcmOpen } from './src/main/ets/crypto/aes-gcm';
export { scrypt } from './src/main/ets/crypto/scrypt';
export { argon2id } from './src/main/ets/crypto/argon2';
export { EnvelopeError, MAX_PLAINTEXT, seal, open, sealWithPassword, openWithPassword, randomKey } from './src/main/ets/crypto/envelope';
export { base32Decode, base32Encode } from './src/main/ets/otp/base32';
export { OtpAlgorithm, OtpParameters, HmacFunction, DEFAULT_PARAMETERS, validateParameters, generateTotp, remainingSeconds } from './src/main/ets/otp/totp';
export { TokenEntry, TokenGroup, displayAccount, closeToken, validateToken, secretFromBase32 } from './src/main/ets/otp/model';
export { SyncDocument, VaultDocument, SyncFormatError, decodeSyncDocument, encodeSyncDocument, closeSyncDocument } from './src/main/ets/sync/sync-document';
export {
  AccountScope, AccountKeyBundle, PasswordParameters, PasswordKeys, AccountEnrollment, PasswordChange,
  PASSWORD_PROFILE, derivePassword, closePasswordKeys, unlockWithPassword, unlockWithRecovery, parseRecoveryKey,
  exportRecoveryKey, managementProof, openSnapshot, sealSnapshot, enroll, changePassword
} from './src/main/ets/account/account-keys';
export {
  HttpMethod, JsonRequest, JsonResponse, JsonTransport, AccountClientError, Session, SyncHead, SyncVersion,
  CloudVaultSnapshot, UnlockMethod, PasswordDeriver, CloudVaultReader, normalizeEmail
} from './src/main/ets/sync/cloud-reader';
export { normalizeAccountOrigin } from './src/main/ets/sync/origin';
