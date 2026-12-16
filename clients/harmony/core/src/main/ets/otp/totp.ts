// RFC 6238 with explicit epoch seconds: callers own the clock and the foreground lifecycle.
// Mirrors core/otp Totp.kt. The HMAC is injected so a platform (cryptoFramework) can supply it,
// while the default is the portable implementation that the vectors exercise.
import type { HashName } from '../crypto/sha';
import { hmac as portableHmac } from '../crypto/sha';
import { ensure } from '../util/bytes';

export type OtpAlgorithm = 'SHA1' | 'SHA256' | 'SHA512';

export interface OtpParameters {
  algorithm: OtpAlgorithm;
  digits: number;
  periodSeconds: number;
}

export type HmacFunction = (algorithm: HashName, key: Uint8Array, data: Uint8Array) => Uint8Array;

export const DEFAULT_PARAMETERS: OtpParameters = { algorithm: 'SHA1', digits: 6, periodSeconds: 30 };

export function validateParameters(parameters: OtpParameters): void {
  ensure(parameters.algorithm === 'SHA1' || parameters.algorithm === 'SHA256' || parameters.algorithm === 'SHA512', 'Unsupported algorithm');
  ensure(parameters.digits === 6 || parameters.digits === 8, 'Unsupported digits');
  ensure(Number.isInteger(parameters.periodSeconds) && parameters.periodSeconds >= 1 && parameters.periodSeconds <= 86400, 'Invalid period');
}

export function generateTotp(
  secret: Uint8Array,
  parameters: OtpParameters,
  epochSeconds: number,
  hmacFunction: HmacFunction = portableHmac,
): string {
  validateParameters(parameters);
  ensure(Number.isSafeInteger(epochSeconds) && epochSeconds >= 0, 'Invalid time');
  const step = Math.floor(epochSeconds / parameters.periodSeconds);
  const counter = new Uint8Array(8);
  const high = Math.floor(step / 4294967296);
  const low = step >>> 0;
  counter[0] = (high >>> 24) & 255;
  counter[1] = (high >>> 16) & 255;
  counter[2] = (high >>> 8) & 255;
  counter[3] = high & 255;
  counter[4] = (low >>> 24) & 255;
  counter[5] = (low >>> 16) & 255;
  counter[6] = (low >>> 8) & 255;
  counter[7] = low & 255;
  const digest = hmacFunction(parameters.algorithm, secret, counter);
  try {
    const offset = digest[digest.length - 1] & 15;
    const binary =
      ((digest[offset] & 127) << 24) | (digest[offset + 1] << 16) | (digest[offset + 2] << 8) | digest[offset + 3];
    const modulus = parameters.digits === 6 ? 1000000 : 100000000;
    let text = String(binary % modulus);
    while (text.length < parameters.digits) {
      text = '0' + text;
    }
    return text;
  } finally {
    digest.fill(0);
    counter.fill(0);
  }
}

export function remainingSeconds(periodSeconds: number, epochSeconds: number): number {
  ensure(
    Number.isInteger(periodSeconds) && periodSeconds >= 1 && periodSeconds <= 86400 && Number.isSafeInteger(epochSeconds) && epochSeconds >= 0,
    'Invalid time parameters',
  );
  return periodSeconds - (epochSeconds % periodSeconds);
}
