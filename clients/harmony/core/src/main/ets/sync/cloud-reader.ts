// Read-only cloud path (CloudVaultReader.kt). Transport is injected so the same logic runs on
// HarmonyOS (@ohos.net.http), under Node tests (a fake server) and later on other clients.
// It never authorizes, writes or clears cloud data.
import type { CryptoProvider } from '../crypto/provider';
import { base64UrlEncode, base64UrlDecodeAny, base64UrlDecode, ensure, XallorError, zeroize } from '../util/bytes';
import { isCanonicalUuid } from '../otp/model';
import type { AccountKeyBundle, AccountScope, PasswordKeys, PasswordParameters } from '../account/account-keys';
import {
  closePasswordKeys,
  derivePassword,
  openSnapshot,
  unlockWithPassword,
  unlockWithRecovery,
  validateBundle,
  validateScope,
} from '../account/account-keys';
import { closeSyncDocument, decodeSyncDocument } from './sync-document';
import type { SyncDocument } from './sync-document';

export type HttpMethod = 'GET' | 'POST' | 'PATCH' | 'PUT';

export interface JsonRequest {
  method: HttpMethod;
  path: string; // origin-relative, e.g. /v1/sync/head
  accessToken: string | null;
  body: string | null; // JSON text
  maxResponseBytes: number;
}

export interface JsonResponse {
  status: number;
  contentType: string | null;
  body: string;
}

/** Platform Transport port: HTTPS only, no redirects, no cookies, bounded responses, cancellable. */
export interface JsonTransport {
  send(request: JsonRequest): Promise<JsonResponse>;
}

export class AccountClientError extends XallorError {
  readonly kind: 'NETWORK' | 'PROTOCOL' | 'REJECTED';
  readonly status: number | null;
  readonly code: string | null;
  constructor(kind: 'NETWORK' | 'PROTOCOL' | 'REJECTED', status: number | null = null, code: string | null = null) {
    super(kind);
    this.name = 'AccountClientError';
    this.kind = kind;
    this.status = status;
    this.code = code;
  }
}

export const MAX_BYTES = 16384;
export const MAX_SNAPSHOT_JSON = 12 * 1024 * 1024;

const KNOWN_ERRORS: string[] = [
  'invalid_credentials', 'invalid_request', 'account_exists', 'account_not_found', 'reauthentication_required',
  'revision_conflict', 'invalid_key_change', 'rate_limited', 'busy', 'mail_unavailable', 'unavailable', 'body_too_large',
  'json_required', 'request_timeout', 'sync_epoch_conflict', 'sync_not_authorized', 'sync_reauthentication_required',
  'sync_confirmation_required', 'idempotency_conflict',
];

type Json = { [key: string]: unknown };

function protocolError(): AccountClientError {
  return new AccountClientError('PROTOCOL');
}

async function call(transport: JsonTransport, request: JsonRequest): Promise<Json> {
  let response: JsonResponse;
  try {
    response = await transport.send(request);
  } catch (error) {
    if (error instanceof AccountClientError) {
      throw error;
    }
    throw new AccountClientError('NETWORK');
  }
  if (response.status >= 300 && response.status <= 399) {
    throw protocolError();
  }
  const type = (response.contentType ?? '').toLowerCase().replace(/\s+/g, '');
  if (type !== 'application/json' && type !== 'application/json;charset=utf-8') {
    throw protocolError();
  }
  let parsed: unknown;
  try {
    parsed = JSON.parse(response.body);
  } catch (_) {
    throw protocolError();
  }
  if (typeof parsed !== 'object' || parsed === null || Array.isArray(parsed)) {
    throw protocolError();
  }
  if (response.status !== 200) {
    const code = (parsed as Json).error;
    throw new AccountClientError('REJECTED', response.status, typeof code === 'string' && KNOWN_ERRORS.indexOf(code) >= 0 ? code : 'request_rejected');
  }
  return parsed as Json;
}

function str(value: unknown): string {
  if (typeof value !== 'string') {
    throw protocolError();
  }
  return value;
}

function int(value: unknown): number {
  if (typeof value !== 'number' || !Number.isSafeInteger(value)) {
    throw protocolError();
  }
  return value;
}

function obj(value: unknown): Json {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) {
    throw protocolError();
  }
  return value as Json;
}

function parseScope(value: unknown): AccountScope {
  const o = obj(value);
  const scope: AccountScope = { accountId: str(o.accountId), vaultId: str(o.vaultId) };
  try {
    validateScope(scope);
  } catch (_) {
    throw protocolError();
  }
  return scope;
}

function sameScope(a: AccountScope, b: AccountScope): boolean {
  return a.accountId === b.accountId && a.vaultId === b.vaultId;
}

export interface SyncVersion {
  generation: string;
  epoch: number;
  revision: number;
}

export interface SyncHead {
  scope: AccountScope;
  version: SyncVersion;
  enabled: boolean;
  requiresConfirmation: boolean;
}

function parseHead(value: unknown): SyncHead {
  const o = obj(value);
  const v = obj(o.version);
  const version: SyncVersion = { generation: str(v.generation), epoch: int(v.epoch), revision: int(v.revision) };
  if (!isCanonicalUuid(version.generation) || version.epoch < 1 || version.revision < 0) {
    throw protocolError();
  }
  const enabled = o.enabled;
  const requires = o.requiresConfirmation === undefined ? false : o.requiresConfirmation;
  if (typeof enabled !== 'boolean' || typeof requires !== 'boolean' || (requires && enabled)) {
    throw protocolError();
  }
  return { scope: parseScope(o.scope), version, enabled, requiresConfirmation: requires };
}

function sameHead(a: SyncHead, b: SyncHead): boolean {
  return (
    sameScope(a.scope, b.scope) && a.version.generation === b.version.generation && a.version.epoch === b.version.epoch &&
    a.version.revision === b.version.revision && a.enabled === b.enabled && a.requiresConfirmation === b.requiresConfirmation
  );
}

/** Server-issued access/refresh tokens are 32 random bytes in canonical Base64URL. */
function checkToken(value: string): string {
  try {
    base64UrlDecode(value, 32).fill(0);
  } catch (_) {
    throw protocolError();
  }
  return value;
}

export interface Session {
  accessToken: string;
  refreshToken: string;
  expiresAt: number;
  refreshExpiresAt: number;
  scope: AccountScope;
  email: string;
  keyRevision: number;
}

function parseSession(value: unknown): Session {
  const o = obj(value);
  const account = obj(o.account);
  const session: Session = {
    accessToken: checkToken(str(o.accessToken)),
    refreshToken: checkToken(str(o.refreshToken)),
    expiresAt: int(o.expiresAt),
    refreshExpiresAt: int(o.refreshExpiresAt),
    scope: parseScope(account.scope),
    email: str(account.email),
    keyRevision: int(account.keyRevision),
  };
  if (session.expiresAt <= 0 || session.refreshExpiresAt < session.expiresAt || session.keyRevision <= 0) {
    throw protocolError();
  }
  return session;
}

/** Mirrors AccountInput.email for ASCII domains; IDN domains must be supplied as punycode. */
export function normalizeEmail(input: string): string {
  ensure(input.length >= 3 && input.length <= 320, 'Invalid email');
  const trimmed = input.trim().toLowerCase();
  const pieces = trimmed.split('@');
  ensure(pieces.length === 2, 'Invalid email');
  const local = pieces[0];
  ensure(
    local.length >= 1 && local.length <= 64 && /^[a-z0-9.!#$%&'*+/=?^_`{|}~-]+$/.test(local) && !local.startsWith('.') &&
      !local.endsWith('.') && !local.includes('..'),
    'Invalid email',
  );
  ensure(/^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$/.test(pieces[1]) && pieces[1].length <= 253, 'Invalid email');
  return trimmed;
}

export interface CloudVaultSnapshot {
  head: SyncHead;
  document: SyncDocument;
}

export type UnlockMethod = { kind: 'password'; password: string } | { kind: 'recovery'; recoveryKey: string };

/**
 * Optional hook so a platform can run the memory-hard Argon2id derivation off its UI thread
 * (HarmonyOS: taskpool). It must return exactly what `derivePassword` returns for the same input.
 */
export type PasswordDeriver = (scope: AccountScope, parameters: PasswordParameters, password: string) => Promise<PasswordKeys>;

export class CloudVaultReader {
  private readonly transport: JsonTransport;
  private readonly crypto: CryptoProvider;
  private readonly deriver: PasswordDeriver | null;
  private closed = false;

  constructor(transport: JsonTransport, crypto: CryptoProvider, deriver: PasswordDeriver | null = null) {
    this.transport = transport;
    this.crypto = crypto;
    this.deriver = deriver;
  }

  close(): void {
    this.closed = true;
  }

  private active(): void {
    if (this.closed) {
      throw new XallorError('Cloud reader cancelled');
    }
  }

  private request(method: HttpMethod, path: string, access: string | null, body: string | null, limit: number): Promise<Json> {
    this.active();
    return call(this.transport, { method, path, accessToken: access, body, maxResponseBytes: limit });
  }

  /** Password login: fetch parameters, derive on the client, authenticate, then read keys. */
  async loginWithPassword(email: string, password: string): Promise<{ session: Session; bundle: AccountKeyBundle; root: Uint8Array }> {
    const normalized = normalizeEmail(email);
    const params = await this.request('POST', '/v1/auth/parameters', null, JSON.stringify({ email: normalized }), MAX_BYTES);
    const scope = parseScope(params.scope);
    const pw = obj(params.password);
    const parameters: PasswordParameters = { salt: str(pw.salt), profile: str(pw.profile) };
    const keys = this.deriver !== null
      ? await this.deriver(scope, parameters, password)
      : derivePassword(this.crypto, scope, parameters, password); // Argon2id
    try {
      this.active();
      const reply = await this.request(
        'POST', '/v1/auth/password', null, JSON.stringify({ email: normalized, authentication: base64UrlEncode(keys.authentication) }), MAX_BYTES,
      );
      const session = parseSession(reply);
      if (session.email !== normalized || !sameScope(session.scope, scope)) {
        throw protocolError();
      }
      const bundle = await this.fetchBundle(session, scope);
      this.active();
      const root = unlockWithPassword(this.crypto, keys, bundle);
      return { session, bundle, root };
    } finally {
      closePasswordKeys(keys);
    }
  }

  async fetchBundle(session: Session, scope: AccountScope): Promise<AccountKeyBundle> {
    const reply = await this.request('GET', '/v1/account/keys', session.accessToken, null, MAX_BYTES);
    const b = obj(reply.bundle);
    const bundleScope = parseScope(b.scope);
    const password = obj(b.password);
    const bundle: AccountKeyBundle = {
      version: int(b.version),
      scope: bundleScope,
      password: { salt: str(password.salt), profile: str(password.profile) },
      recoveryId: str(b.recoveryId),
      passwordWrap: str(b.passwordWrap),
      recoveryWrap: str(b.recoveryWrap),
    };
    try {
      validateBundle(bundle);
    } catch (_) {
      throw protocolError();
    }
    if (int(reply.revision) <= 0 || !sameScope(bundleScope, scope)) {
      throw protocolError();
    }
    return bundle;
  }

  /** New-device path with a recovery key and an existing session (email-code session established elsewhere). */
  unlockWithRecoveryKey(recoveryKey: string, bundle: AccountKeyBundle): Uint8Array {
    return unlockWithRecovery(this.crypto, recoveryKey, bundle);
  }

  /** Read and decrypt the cloud snapshot. The caller owns `root` and the returned document. */
  async read(session: Session, root: Uint8Array): Promise<CloudVaultSnapshot> {
    this.active();
    ensure(root.length === 32, 'Invalid key size');
    const scope = session.scope;
    const head = parseHead(await this.request('GET', '/v1/sync/head', session.accessToken, null, MAX_BYTES));
    if (!sameScope(head.scope, scope) || !head.enabled || head.requiresConfirmation || head.version.revision <= 0) {
      throw new XallorError('Cloud vault is not available');
    }
    const snapshot = obj(await this.request('GET', '/v1/sync/snapshot', session.accessToken, null, MAX_SNAPSHOT_JSON));
    if (!sameHead(parseHead(snapshot.head), head) || typeof snapshot.ciphertext !== 'string') {
      throw protocolError();
    }
    let document: SyncDocument | null = null;
    try {
      const plaintext = openSnapshot(this.crypto, root, scope, base64UrlDecodeAny(snapshot.ciphertext), head.version.epoch, head.version.revision);
      try {
        document = decodeSyncDocument(plaintext);
      } finally {
        zeroize(plaintext);
      }
      this.active();
      const again = parseHead(await this.request('GET', '/v1/sync/head', session.accessToken, null, MAX_BYTES));
      if (!sameHead(again, head)) {
        throw protocolError();
      }
      const published = document;
      document = null;
      return { head, document: published };
    } finally {
      if (document !== null) {
        closeSyncDocument(document);
      }
    }
  }
}
