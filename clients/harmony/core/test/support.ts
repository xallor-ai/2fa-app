import { randomBytes } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';
import { createPortableCrypto } from '../src/main/ets/crypto/provider';

const here = dirname(fileURLToPath(import.meta.url));

/** Repository root: clients/harmony/core/test -> four levels up. */
export const REPO_ROOT = resolve(here, '../../../..');

export const crypto = createPortableCrypto((n: number) => new Uint8Array(randomBytes(n)));

export function readJson(relativeToRepo: string): any {
  return JSON.parse(readFileSync(resolve(REPO_ROOT, relativeToRepo), 'utf8'));
}
