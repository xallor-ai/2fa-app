import {
  AccountClientError, CloudVaultReader, SyncDocument, TokenEntry, TokenGroup, closeSyncDocument, decodeSyncDocument,
  displayAccount, encodeSyncDocument, generateTotp, normalizeAccountOrigin, remainingSeconds, utf8Decode, utf8Encode, zeroize,
} from 'xallor_core';
import { Clock, KeyProtection, SensitiveClipboard, UserPresence, VaultStorage } from '../platform/Ports';
import { HttpsTransport } from '../platform/HttpsTransport';
import { createCrypto } from '../platform/SecureRandom';
import { deriveInWorker } from '../platform/PasswordWorker';

const CACHE_FILE = 'vault.cache';
const SETTINGS_FILE = 'settings.json';
export const CLIPBOARD_LIFETIME_MILLIS = 30000;

export class CodeRow {
  id: string = '';
  issuer: string = '';
  account: string = '';
  group: string = '';
  code: string = '';
  remaining: number = 0;
  period: number = 30;
}

export class SignInOutcome {
  cached: boolean = false;
  notice: string = '';
}

/** Maps failures to fixed, content-free messages. Raw error text could echo secrets and is never shown. */
export function describeFailure(error: Error): string {
  if (error instanceof AccountClientError) {
    if (error.kind === 'NETWORK') {
      return '网络不可用或连接超时';
    }
    if (error.kind === 'PROTOCOL') {
      return '服务返回了无法识别的响应';
    }
    if (error.code === 'invalid_credentials') {
      return '邮箱或密码不正确';
    }
    if (error.code === 'rate_limited') {
      return '尝试过于频繁,请稍后再试';
    }
    return '服务拒绝了请求';
  }
  return '操作失败';
}

/** Orchestrates the read-only cloud flow, the encrypted local cache and the display model. */
export class AppController {
  private readonly storage: VaultStorage;
  private readonly keys: KeyProtection;
  private readonly presence: UserPresence;
  private readonly clipboard: SensitiveClipboard;
  private readonly clock: Clock;
  private document: SyncDocument | null = null;

  constructor(storage: VaultStorage, keys: KeyProtection, presence: UserPresence, clipboard: SensitiveClipboard, clock: Clock) {
    this.storage = storage;
    this.keys = keys;
    this.presence = presence;
    this.clipboard = clipboard;
    this.clock = clock;
  }

  hasCache(): boolean {
    try {
      return this.storage.read(CACHE_FILE) !== null;
    } catch (error) {
      return false;
    }
  }

  isUnlocked(): boolean {
    return this.document !== null;
  }

  savedOrigin(): string {
    try {
      const bytes = this.storage.read(SETTINGS_FILE);
      if (bytes === null) {
        return '';
      }
      const parsed = JSON.parse(utf8Decode(bytes)) as Record<string, string>;
      return normalizeAccountOrigin(parsed['origin']);
    } catch (error) {
      return '';
    }
  }

  /** Password sign-in, read-only fetch of the cloud snapshot and (best effort) encrypted local caching. */
  async signIn(origin: string, email: string, password: string): Promise<SignInOutcome> {
    const normalized = normalizeAccountOrigin(origin);
    const reader = new CloudVaultReader(new HttpsTransport(normalized), createCrypto(), deriveInWorker);
    const outcome = new SignInOutcome();
    try {
      const login = await reader.loginWithPassword(email, password);
      try {
        const snapshot = await reader.read(login.session, login.root);
        this.lock();
        this.document = snapshot.document;
        this.storage.writeAtomic(SETTINGS_FILE, utf8Encode(JSON.stringify({ origin: normalized })));
        outcome.cached = await this.saveCache(snapshot.document);
        if (!outcome.cached) {
          outcome.notice = '本地加密缓存不可用,仅在本次会话内显示';
        }
      } finally {
        zeroize(login.root);
      }
    } finally {
      reader.close();
    }
    return outcome;
  }

  private async saveCache(document: SyncDocument): Promise<boolean> {
    const plaintext = encodeSyncDocument(document);
    try {
      const sealed = await this.keys.seal(plaintext);
      this.storage.writeAtomic(CACHE_FILE, sealed);
      return true;
    } catch (error) {
      return false;
    } finally {
      zeroize(plaintext);
    }
  }

  /** Opens the cached vault after a successful device PIN/biometric check. */
  async unlockCache(): Promise<boolean> {
    if (!(await this.presence.verify('验证身份以查看验证码'))) {
      return false;
    }
    const sealed = this.storage.read(CACHE_FILE);
    if (sealed === null) {
      return false;
    }
    const plaintext = await this.keys.open(sealed);
    try {
      const document = decodeSyncDocument(plaintext);
      this.lock();
      this.document = document;
      return true;
    } finally {
      zeroize(plaintext);
    }
  }

  /** Wipes secrets from memory. The encrypted cache stays on disk. */
  lock(): void {
    if (this.document !== null) {
      closeSyncDocument(this.document);
      this.document = null;
    }
  }

  /** Removes the cache and the keystore key; the next start requires a fresh sign-in. */
  async forget(): Promise<void> {
    this.lock();
    this.storage.remove(CACHE_FILE);
    await this.keys.destroy();
  }

  rows(): CodeRow[] {
    const document = this.document;
    if (document === null) {
      return [];
    }
    const now = this.clock.epochSeconds();
    const groups = new Map<string, string>();
    document.vault.groups.forEach((group: TokenGroup) => {
      groups.set(group.id, group.name);
    });
    const rows: CodeRow[] = [];
    document.vault.entries.forEach((entry: TokenEntry) => {
      const row = new CodeRow();
      row.id = entry.id;
      row.issuer = entry.issuer;
      row.account = displayAccount(entry);
      row.group = entry.groupId !== null && groups.has(entry.groupId) ? (groups.get(entry.groupId) ?? '') : '';
      row.code = generateTotp(entry.secret, entry.parameters, now);
      row.remaining = remainingSeconds(entry.parameters.periodSeconds, now);
      row.period = entry.parameters.periodSeconds;
      rows.push(row);
    });
    rows.sort((a: CodeRow, b: CodeRow) => (a.issuer + a.account).localeCompare(b.issuer + b.account));
    return rows;
  }

  copy(code: string): void {
    this.clipboard.copy(code, CLIPBOARD_LIFETIME_MILLIS);
  }
}
