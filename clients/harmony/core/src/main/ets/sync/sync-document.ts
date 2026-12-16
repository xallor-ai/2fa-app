// Read side of the sync document wire format (core/sync SyncDocumentCodec + core/vault VaultCodec).
// Strictness mirrors the Kotlin decoder: unknown keys, bad versions and bad references are rejected,
// and parser details never leak into error messages (they could contain secrets).
import { base32Decode, base32Encode } from '../otp/base32';
import type { TokenEntry, TokenGroup } from '../otp/model';
import { closeToken, isUuid, validateToken, validLabel } from '../otp/model';
import type { OtpAlgorithm } from '../otp/totp';
import { utf8Decode, utf8Encode, XallorError } from '../util/bytes';

export class SyncFormatError extends XallorError {
  constructor() {
    super('Invalid sync document');
    this.name = 'SyncFormatError';
  }
}

export interface VaultDocument {
  entries: TokenEntry[];
  groups: TokenGroup[];
}

export interface SyncDocument {
  vault: VaultDocument;
  deletedGroups: string[];
}

const LIMIT = 8 * 1024 * 1024;

type JsonObject = { [key: string]: unknown };

function asObject(value: unknown, allowed: string[], required: string[]): JsonObject {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) {
    throw new SyncFormatError();
  }
  const object = value as JsonObject;
  for (const key of Object.keys(object)) {
    if (allowed.indexOf(key) < 0) {
      throw new SyncFormatError();
    }
  }
  for (const key of required) {
    if (!(key in object)) {
      throw new SyncFormatError();
    }
  }
  return object;
}

function asString(value: unknown): string {
  if (typeof value !== 'string') {
    throw new SyncFormatError();
  }
  return value;
}

function optionalString(value: unknown): string | null {
  return value === undefined || value === null ? null : asString(value);
}

function asInt(value: unknown): number {
  if (typeof value !== 'number' || !Number.isSafeInteger(value)) {
    throw new SyncFormatError();
  }
  return value;
}

function asArray(value: unknown): unknown[] {
  if (!Array.isArray(value)) {
    throw new SyncFormatError();
  }
  return value;
}

const TOKEN_KEYS = ['id', 'issuer', 'account', 'alias', 'secret', 'algorithm', 'digits', 'period', 'groupId', 'iconId'];

function decodeToken(raw: unknown): TokenEntry {
  const o = asObject(raw, TOKEN_KEYS, ['id', 'issuer', 'account', 'secret', 'algorithm', 'digits', 'period']);
  const algorithm = asString(o.algorithm);
  if (algorithm !== 'SHA1' && algorithm !== 'SHA256' && algorithm !== 'SHA512') {
    throw new SyncFormatError();
  }
  const token: TokenEntry = {
    id: asString(o.id),
    issuer: asString(o.issuer),
    accountLabel: asString(o.account),
    accountAlias: optionalString(o.alias),
    secret: base32Decode(asString(o.secret)),
    parameters: { algorithm: algorithm as OtpAlgorithm, digits: asInt(o.digits), periodSeconds: asInt(o.period) },
    groupId: optionalString(o.groupId),
    iconId: optionalString(o.iconId),
  };
  try {
    validateToken(token);
  } catch (error) {
    closeToken(token);
    throw error;
  }
  return token;
}

function decodeGroup(raw: unknown): TokenGroup {
  const o = asObject(raw, ['id', 'name', 'order'], ['id', 'name']);
  const group: TokenGroup = { id: asString(o.id), name: asString(o.name), order: o.order === undefined ? 0 : asInt(o.order) };
  if (!isUuid(group.id) || !validLabel(group.name)) {
    throw new SyncFormatError();
  }
  return group;
}

function decodeVault(raw: unknown): VaultDocument {
  const o = asObject(raw, ['version', 'entries', 'groups', 'extensions', 'deletions', 'pendingUndo'], ['version', 'entries', 'groups']);
  const version = asInt(o.version);
  const rawEntries = asArray(o.entries);
  const rawGroups = asArray(o.groups);
  const deletions = o.deletions === undefined ? [] : asArray(o.deletions);
  if (
    version < 1 || version > 2 || rawEntries.length > 10000 || rawGroups.length > 100 || deletions.length > 10000 ||
    (version === 1 && (deletions.length > 0 || o.pendingUndo !== undefined && o.pendingUndo !== null))
  ) {
    throw new SyncFormatError();
  }
  const entries: TokenEntry[] = [];
  try {
    for (const item of rawEntries) {
      entries.push(decodeToken(item));
    }
    const groups = rawGroups.map(decodeGroup);
    const ids = new Set<string>(entries.map((e: TokenEntry) => e.id));
    const groupIds = new Set<string>(groups.map((g: TokenGroup) => g.id));
    if (ids.size !== entries.length || groupIds.size !== groups.length) {
      throw new SyncFormatError();
    }
    for (const entry of entries) {
      if (entry.groupId !== null && !groupIds.has(entry.groupId)) {
        throw new SyncFormatError();
      }
    }
    return { entries, groups };
  } catch (_) {
    entries.forEach(closeToken);
    throw new SyncFormatError();
  }
}

export function decodeSyncDocument(bytes: Uint8Array): SyncDocument {
  try {
    if (bytes.length > LIMIT) {
      throw new SyncFormatError();
    }
    const root = asObject(JSON.parse(utf8Decode(bytes)), ['version', 'vault', 'deletedGroups'], ['version', 'vault', 'deletedGroups']);
    const deleted = asArray(root.deletedGroups).map(asString);
    if (asInt(root.version) !== 1 || deleted.length > 10000 || new Set<string>(deleted).size !== deleted.length || !deleted.every(isUuid)) {
      throw new SyncFormatError();
    }
    const vault = decodeVault(root.vault);
    if (vault.groups.some((g: TokenGroup) => deleted.indexOf(g.id) >= 0)) {
      vault.entries.forEach(closeToken);
      throw new SyncFormatError();
    }
    return { vault, deletedGroups: deleted };
  } catch (_) {
    throw new SyncFormatError(); // Parser exceptions may embed secrets; never propagate them.
  }
}

/**
 * Local-cache encoding: the same wire format the strict decoder reads (vault v1: entries and
 * groups only; Kotlin-side deletions/undo/extensions are not needed by a read-only client).
 * The caller must zeroize the returned bytes (they contain secrets) and encrypt before persisting.
 */
export function encodeSyncDocument(document: SyncDocument): Uint8Array {
  const entries = document.vault.entries.map((t: TokenEntry) => {
    const item: { [key: string]: unknown } = {
      id: t.id,
      issuer: t.issuer,
      account: t.accountLabel,
      secret: base32Encode(t.secret),
      algorithm: t.parameters.algorithm,
      digits: t.parameters.digits,
      period: t.parameters.periodSeconds,
    };
    if (t.accountAlias !== null) {
      item.alias = t.accountAlias;
    }
    if (t.groupId !== null) {
      item.groupId = t.groupId;
    }
    if (t.iconId !== null) {
      item.iconId = t.iconId;
    }
    return item;
  });
  const groups = document.vault.groups.map((g: TokenGroup) => ({ id: g.id, name: g.name, order: g.order }));
  return utf8Encode(JSON.stringify({ version: 1, vault: { version: 1, entries, groups }, deletedGroups: document.deletedGroups }));
}

export function closeSyncDocument(document: SyncDocument): void {
  document.vault.entries.forEach(closeToken);
}
