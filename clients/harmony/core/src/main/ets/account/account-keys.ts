// Account key protocol v1 (docs/account-key-protocol.md), client side. Mirrors core/account
// AccountKeys.kt. Passwords arrive as strings (ArkTS has no CharArray); callers must still drop
// references promptly and never log them. Derived key material is zeroized after use.
import type { CryptoProvider } from '../crypto/provider';
import { EnvelopeError, open, seal } from '../crypto/envelope';
import { base64UrlDecode, base64UrlEncode, ensure, utf8Encode, XallorError, zeroize } from '../util/bytes';
import { isCanonicalUuid } from '../otp/model';

export const PASSWORD_PROFILE = 'argon2id-v19-m65536-t3-p1-hkdf-sha256-v1';
export const WRAPPED_KEY_SIZE = 90;
const RECOVERY_PREFIX = 'xrk1_';

export interface AccountScope {
  accountId: string;
  vaultId: string;
}

export interface PasswordParameters {
  salt: string; // 32 bytes, canonical Base64URL
  profile: string;
}

export interface AccountKeyBundle {
  version: number;
  scope: AccountScope;
  password: PasswordParameters;
  recoveryId: string;
  passwordWrap: string;
  recoveryWrap: string;
}

export interface PasswordKeys {
  scope: AccountScope;
  parameters: PasswordParameters;
  authentication: Uint8Array;
  wrapping: Uint8Array;
}

function scopeContext(scope: AccountScope, purpose: string): string {
  return `xallor:account:v1:${purpose}:${scope.accountId}:${scope.vaultId}`;
}

function passwordContext(scope: AccountScope, parameters: PasswordParameters): string {
  return `${scopeContext(scope, 'password-wrap')}:${parameters.profile}:${parameters.salt}`;
}

function recoveryContext(bundle: AccountKeyBundle): string {
  return `${scopeContext(bundle.scope, 'recovery-wrap')}:${bundle.recoveryId}`;
}

/** HKDF-SHA256, empty salt, 32 byte output, info = UTF-8 purpose. */
export function expand(crypto: CryptoProvider, input: Uint8Array, purpose: string): Uint8Array {
  return crypto.hkdfSha256(input, new Uint8Array(0), utf8Encode(purpose), 32);
}

export function validateScope(scope: AccountScope): void {
  ensure(isCanonicalUuid(scope.accountId) && isCanonicalUuid(scope.vaultId), 'Invalid identity');
}

export function validatePasswordParameters(parameters: PasswordParameters): void {
  ensure(parameters.profile === PASSWORD_PROFILE, 'Unsupported password profile');
  base64UrlDecode(parameters.salt, 32).fill(0);
}

export function validateBundle(bundle: AccountKeyBundle): void {
  ensure(bundle.version === 1, 'Unsupported account key format');
  validateScope(bundle.scope);
  validatePasswordParameters(bundle.password);
  ensure(isCanonicalUuid(bundle.recoveryId), 'Invalid identity');
  base64UrlDecode(bundle.passwordWrap, WRAPPED_KEY_SIZE);
  base64UrlDecode(bundle.recoveryWrap, WRAPPED_KEY_SIZE);
}

function codePointCount(text: string): number {
  let count = 0;
  for (let i = 0; i < text.length; i++) {
    const code = text.charCodeAt(i);
    if (code >= 0xd800 && code <= 0xdbff && i + 1 < text.length) {
      const next = text.charCodeAt(i + 1);
      if (next >= 0xdc00 && next <= 0xdfff) {
        i++;
      }
    }
    count++;
  }
  return count;
}

/** The only Argon2id profile ever accepted; cost is never taken from the server. */
export function derivePasswordMaterial(crypto: CryptoProvider, password: string, parameters: PasswordParameters): Uint8Array {
  ensure(password.length <= 1024 && codePointCount(password) >= 12, 'Password must contain 12 to 1024 characters');
  validatePasswordParameters(parameters);
  let input: Uint8Array;
  try {
    input = utf8Encode(password);
  } catch (_) {
    throw new XallorError('Invalid password encoding');
  }
  const salt = base64UrlDecode(parameters.salt, 32);
  try {
    return crypto.argon2id(input, salt, 65536, 3, 1, 32);
  } finally {
    zeroize(input);
    zeroize(salt);
  }
}

export function derivePassword(crypto: CryptoProvider, scope: AccountScope, parameters: PasswordParameters, password: string): PasswordKeys {
  validateScope(scope);
  const root = derivePasswordMaterial(crypto, password, parameters);
  try {
    return {
      scope,
      parameters,
      authentication: expand(crypto, root, scopeContext(scope, 'password-auth')),
      wrapping: expand(crypto, root, scopeContext(scope, 'password-key')),
    };
  } finally {
    zeroize(root);
  }
}

export function closePasswordKeys(keys: PasswordKeys): void {
  zeroize(keys.authentication);
  zeroize(keys.wrapping);
}

function sameScope(a: AccountScope, b: AccountScope): boolean {
  return a.accountId === b.accountId && a.vaultId === b.vaultId;
}

function openRoot(crypto: CryptoProvider, wrapped: string, key: Uint8Array, context: string): Uint8Array {
  const plaintext = open(crypto, base64UrlDecode(wrapped, WRAPPED_KEY_SIZE), key, context);
  if (plaintext.length !== 32) {
    zeroize(plaintext);
    throw new EnvelopeError();
  }
  return plaintext;
}

/** Returns the 32-byte cloud root key. Caller owns it and must zeroize it. */
export function unlockWithPassword(crypto: CryptoProvider, keys: PasswordKeys, bundle: AccountKeyBundle): Uint8Array {
  validateBundle(bundle);
  ensure(
    sameScope(bundle.scope, keys.scope) && bundle.password.salt === keys.parameters.salt && bundle.password.profile === keys.parameters.profile,
    'Account key context mismatch',
  );
  return openRoot(crypto, bundle.passwordWrap, keys.wrapping, passwordContext(keys.scope, keys.parameters));
}

export function parseRecoveryKey(text: string): Uint8Array {
  ensure(text.length === 48 && text.startsWith(RECOVERY_PREFIX), 'Invalid recovery key');
  try {
    return base64UrlDecode(text.substring(RECOVERY_PREFIX.length), 32);
  } catch (_) {
    throw new XallorError('Invalid recovery key');
  }
}

export function exportRecoveryKey(recovery: Uint8Array): string {
  return RECOVERY_PREFIX + base64UrlEncode(recovery);
}

export function unlockWithRecovery(crypto: CryptoProvider, recoveryText: string, bundle: AccountKeyBundle): Uint8Array {
  validateBundle(bundle);
  const recovery = parseRecoveryKey(recoveryText);
  const context = recoveryContext(bundle);
  const key = expand(crypto, recovery, context);
  try {
    return openRoot(crypto, bundle.recoveryWrap, key, context);
  } finally {
    zeroize(recovery);
    zeroize(key);
  }
}

export function managementProof(crypto: CryptoProvider, root: Uint8Array, scope: AccountScope): Uint8Array {
  return expand(crypto, root, scopeContext(scope, 'key-management'));
}

function snapshotParts(scope: AccountScope, epoch: number, revision: number): string[] {
  ensure(Number.isSafeInteger(epoch) && epoch > 0 && Number.isSafeInteger(revision) && revision > 0, 'Invalid snapshot identity');
  return [`${scopeContext(scope, 'snapshot')}:${epoch}:${revision}`, `${scopeContext(scope, 'snapshot-key')}:${epoch}`];
}

export function openSnapshot(crypto: CryptoProvider, root: Uint8Array, scope: AccountScope, ciphertext: Uint8Array, epoch: number, revision: number): Uint8Array {
  const parts = snapshotParts(scope, epoch, revision);
  const key = expand(crypto, root, parts[1]);
  try {
    return open(crypto, ciphertext, key, parts[0]);
  } finally {
    zeroize(key);
  }
}

export function sealSnapshot(crypto: CryptoProvider, root: Uint8Array, scope: AccountScope, plaintext: Uint8Array, epoch: number, revision: number): Uint8Array {
  const parts = snapshotParts(scope, epoch, revision);
  const key = expand(crypto, root, parts[1]);
  try {
    return seal(crypto, plaintext, key, parts[0]);
  } finally {
    zeroize(key);
  }
}

function randomUuid(crypto: CryptoProvider): string {
  const b = crypto.randomBytes(16);
  b[6] = (b[6] & 0x0f) | 0x40;
  b[8] = (b[8] & 0x3f) | 0x80;
  const h: string[] = [];
  for (let i = 0; i < 16; i++) {
    h.push((b[i] < 16 ? '0' : '') + b[i].toString(16));
  }
  return `${h.slice(0, 4).join('')}-${h.slice(4, 6).join('')}-${h.slice(6, 8).join('')}-${h.slice(8, 10).join('')}-${h.slice(10).join('')}`;
}

export interface AccountEnrollment {
  bundle: AccountKeyBundle;
  root: Uint8Array;
  recoveryKey: string;
  authentication: Uint8Array;
}

/** Registration: random root + recovery key, wrapped under the password and the recovery key. */
export function enroll(crypto: CryptoProvider, scope: AccountScope, password: string): AccountEnrollment {
  validateScope(scope);
  const root = crypto.randomBytes(32);
  const recovery = crypto.randomBytes(32);
  const salt = crypto.randomBytes(32);
  const parameters: PasswordParameters = { salt: base64UrlEncode(salt), profile: PASSWORD_PROFILE };
  const keys = derivePassword(crypto, scope, parameters, password);
  try {
    const recoveryId = randomUuid(crypto);
    const context = `${scopeContext(scope, 'recovery-wrap')}:${recoveryId}`;
    const recoveryWrapKey = expand(crypto, recovery, context);
    const recoveryWrap = base64UrlEncode(seal(crypto, root, recoveryWrapKey, context));
    zeroize(recoveryWrapKey);
    const passwordWrap = base64UrlEncode(seal(crypto, root, keys.wrapping, passwordContext(scope, parameters)));
    const bundle: AccountKeyBundle = { version: 1, scope, password: parameters, recoveryId, passwordWrap, recoveryWrap };
    validateBundle(bundle);
    return { bundle, root, recoveryKey: exportRecoveryKey(recovery), authentication: Uint8Array.from(keys.authentication) };
  } finally {
    zeroize(salt);
    zeroize(recovery);
    closePasswordKeys(keys);
  }
}

export interface PasswordChange {
  bundle: AccountKeyBundle;
  authentication: Uint8Array;
}

/** Produces a replacement proposal: new salt/auth/password wrap; root and recovery wrap unchanged. */
export function changePassword(crypto: CryptoProvider, bundle: AccountKeyBundle, root: Uint8Array, password: string): PasswordChange {
  validateBundle(bundle);
  ensure(root.length === 32, 'Invalid key size');
  const parameters: PasswordParameters = { salt: base64UrlEncode(crypto.randomBytes(32)), profile: PASSWORD_PROFILE };
  const keys = derivePassword(crypto, bundle.scope, parameters, password);
  try {
    const passwordWrap = base64UrlEncode(seal(crypto, root, keys.wrapping, passwordContext(bundle.scope, parameters)));
    return { bundle: { ...bundle, password: parameters, passwordWrap }, authentication: Uint8Array.from(keys.authentication) };
  } finally {
    closePasswordKeys(keys);
  }
}
