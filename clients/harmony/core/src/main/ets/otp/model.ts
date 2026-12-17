// Token model mirroring core/model Token.kt. Secrets are plain byte arrays here (there is no
// finalizer/Closeable in ArkTS); owners must call `closeToken` and never log or stringify tokens.
import { base32Decode } from './base32';
import type { OtpParameters } from './totp';
import { validateParameters } from './totp';
import { ensure } from '../util/bytes';

export interface TokenEntry {
  id: string;
  issuer: string;
  accountLabel: string;
  accountAlias: string | null;
  secret: Uint8Array;
  parameters: OtpParameters;
  groupId: string | null;
  iconId: string | null;
}

export interface TokenGroup {
  id: string;
  name: string;
  order: number;
}

const UUID_PATTERN = /^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$/;

export function isUuid(value: string): boolean {
  return UUID_PATTERN.test(value);
}

/** Canonical lower-case UUID, as `requireCanonicalId` in the protocol module demands. */
export function isCanonicalUuid(value: string): boolean {
  return value.length === 36 && isUuid(value) && value === value.toLowerCase();
}

// Kotlin `Char.isWhitespace()` = Character.isWhitespace || Character.isSpaceChar.
function isKotlinWhitespace(code: number): boolean {
  return (
    (code >= 0x09 && code <= 0x0d) ||
    (code >= 0x1c && code <= 0x20) ||
    code === 0xa0 ||
    code === 0x1680 ||
    (code >= 0x2000 && code <= 0x200a) ||
    code === 0x2028 ||
    code === 0x2029 ||
    code === 0x202f ||
    code === 0x205f ||
    code === 0x3000
  );
}

function isIsoControl(code: number): boolean {
  return code <= 0x1f || (code >= 0x7f && code <= 0x9f);
}

export function validLabel(value: string, allowEmpty: boolean = false): boolean {
  if (value.length > 256) {
    return false;
  }
  let blank = true;
  for (let i = 0; i < value.length; i++) {
    const code = value.charCodeAt(i);
    if (isIsoControl(code)) {
      return false;
    }
    if (!isKotlinWhitespace(code)) {
      blank = false;
    }
  }
  return allowEmpty || !blank;
}

export function validateToken(token: TokenEntry): void {
  ensure(token.secret.length >= 10 && token.secret.length <= 128, 'Invalid secret length');
  ensure(validLabel(token.issuer, true), 'Invalid issuer');
  ensure(validLabel(token.accountLabel), 'Invalid account label');
  ensure(token.accountAlias === null || validLabel(token.accountAlias, true), 'Invalid alias');
  ensure(isUuid(token.id), 'Invalid token id');
  validateParameters(token.parameters);
}

export function displayAccount(token: TokenEntry): string {
  const alias = token.accountAlias;
  return alias !== null && alias.trim().length > 0 ? alias : token.accountLabel;
}

export function closeToken(token: TokenEntry): void {
  token.secret.fill(0);
}

export function secretFromBase32(text: string): Uint8Array {
  return base32Decode(text);
}
