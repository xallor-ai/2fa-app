import { AccountScope, OtpAlgorithm, OtpParameters, bytesToHex, generateTotp, utf8Encode } from 'xallor_core';
import { KeyProtection, VaultStorage } from '../platform/Ports';
import { secureRandomBytes } from '../platform/SecureRandom';
import { deriveInWorker } from '../platform/PasswordWorker';

export class SelfTestLine {
  name: string;
  ok: boolean;
  detail: string;

  constructor(name: string, ok: boolean, detail: string) {
    this.name = name;
    this.ok = ok;
    this.detail = detail;
  }
}

// Public values only (RFC 6238 appendix B and core/account/src/test/resources/account-key-v1.json).
const RFC_SECRETS: string[] = [
  '12345678901234567890',
  '12345678901234567890123456789012',
  '1234567890123456789012345678901234567890123456789012345678901234',
];
const RFC_ALGORITHMS: OtpAlgorithm[] = ['SHA1', 'SHA256', 'SHA512'];
const RFC_EXPECTED: string[] = ['94287082', '46119246', '90693936'];

const FIXTURE_PASSWORD = 'Xallor public vector 2026 中文🔑';
const FIXTURE_SALT = 'QEFCQ0RFRkdISUpLTE1OT1BRUlNUVVZXWFlaW1xdXl8';
const FIXTURE_PROFILE = 'argon2id-v19-m65536-t3-p1-hkdf-sha256-v1';
const FIXTURE_AUTHENTICATION = 'dda16cf7e09de73be551e3c2c3d299feaaac2652d0f95a9380530f8c14853a28';

function message(error: Error): string {
  return error.name;
}

/**
 * On-device checks for the parts that cannot be verified off-device: the ArkTS runtime against public
 * vectors, the taskpool worker, and the keystore / file adapters. Prints no secrets.
 */
export async function runSelfTest(storage: VaultStorage, keys: KeyProtection): Promise<SelfTestLine[]> {
  const lines: SelfTestLine[] = [];

  try {
    let all = true;
    for (let i = 0; i < RFC_SECRETS.length; i++) {
      const parameters: OtpParameters = { algorithm: RFC_ALGORITHMS[i], digits: 8, periodSeconds: 30 };
      if (generateTotp(utf8Encode(RFC_SECRETS[i]), parameters, 59) !== RFC_EXPECTED[i]) {
        all = false;
      }
    }
    lines.push(new SelfTestLine('RFC 6238 向量 (SHA1/256/512)', all, all ? '3/3' : '不一致'));
  } catch (error) {
    lines.push(new SelfTestLine('RFC 6238 向量 (SHA1/256/512)', false, message(error as Error)));
  }

  try {
    const a = secureRandomBytes(32);
    const b = secureRandomBytes(32);
    const ok = bytesToHex(a) !== bytesToHex(b) && a.some((v: number) => v !== 0);
    lines.push(new SelfTestLine('系统随机数', ok, ok ? '32 字节' : '异常'));
  } catch (error) {
    lines.push(new SelfTestLine('系统随机数', false, message(error as Error)));
  }

  try {
    const scope: AccountScope = { accountId: '11111111-1111-4111-8111-111111111111', vaultId: '22222222-2222-4222-8222-222222222222' };
    const started = Date.now();
    const derived = await deriveInWorker(scope, { salt: FIXTURE_SALT, profile: FIXTURE_PROFILE }, FIXTURE_PASSWORD);
    const elapsed = Date.now() - started;
    const ok = bytesToHex(derived.authentication) === FIXTURE_AUTHENTICATION;
    lines.push(new SelfTestLine('Argon2id 工作线程 (账号向量)', ok, `${ok ? '一致' : '不一致'}, ${elapsed} ms`));
  } catch (error) {
    lines.push(new SelfTestLine('Argon2id 工作线程 (账号向量)', false, message(error as Error)));
  }

  try {
    const payload = utf8Encode('xallor self test payload');
    const sealed = await keys.seal(payload);
    const opened = await keys.open(sealed);
    const roundTrip = bytesToHex(opened) === bytesToHex(payload);
    const tampered = sealed.slice();
    tampered[tampered.length - 1] ^= 1;
    let rejected = false;
    try {
      await keys.open(tampered);
    } catch (error) {
      rejected = true;
    }
    lines.push(new SelfTestLine('HUKS 密封/解封与篡改检测', roundTrip && rejected, `往返${roundTrip ? '通过' : '失败'}, 篡改${rejected ? '被拒绝' : '未被拒绝'}`));
  } catch (error) {
    lines.push(new SelfTestLine('HUKS 密封/解封与篡改检测', false, message(error as Error)));
  }

  try {
    const name = 'selftest.bin';
    const first = secureRandomBytes(1024);
    const second = secureRandomBytes(2048);
    storage.writeAtomic(name, first);
    storage.writeAtomic(name, second);
    const back = storage.read(name);
    const ok = back !== null && bytesToHex(back) === bytesToHex(second);
    storage.remove(name);
    const gone = storage.read(name) === null;
    lines.push(new SelfTestLine('原子文件存储', ok && gone, ok && gone ? '覆盖写/读/删除通过' : '异常'));
  } catch (error) {
    lines.push(new SelfTestLine('原子文件存储', false, message(error as Error)));
  }
  return lines;
}
