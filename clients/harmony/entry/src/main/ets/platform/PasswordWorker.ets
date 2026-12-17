import { taskpool } from '@kit.ArkTS';
import { AccountScope, PasswordKeys, PasswordParameters, createPortableCrypto, derivePassword } from 'xallor_core';

/**
 * Argon2id (64 MiB, t=3) is far too heavy for the UI thread. It runs in a taskpool worker with the same
 * portable implementation the Golden Vectors verify; only the derived keys come back.
 */
@Concurrent
function deriveTask(accountId: string, vaultId: string, salt: string, profile: string, password: string): Uint8Array[] {
  const crypto = createPortableCrypto((_length: number): Uint8Array => {
    throw new Error('No entropy source in the derivation worker');
  });
  const scope: AccountScope = { accountId: accountId, vaultId: vaultId };
  const parameters: PasswordParameters = { salt: salt, profile: profile };
  const keys = derivePassword(crypto, scope, parameters, password);
  return [keys.authentication, keys.wrapping];
}

export async function deriveInWorker(scope: AccountScope, parameters: PasswordParameters, password: string): Promise<PasswordKeys> {
  const task = new taskpool.Task(deriveTask, scope.accountId, scope.vaultId, parameters.salt, parameters.profile, password);
  const result = (await taskpool.execute(task)) as Uint8Array[];
  if (result.length !== 2 || result[0].length !== 32 || result[1].length !== 32) {
    throw new Error('Derivation worker returned an invalid result');
  }
  return { scope: scope, parameters: parameters, authentication: result[0], wrapping: result[1] };
}
