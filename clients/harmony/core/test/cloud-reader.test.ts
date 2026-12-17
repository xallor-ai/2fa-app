// End-to-end read path against an in-memory fake of the production server routes, using real
// enrollment output (Argon2id, XALE) so transport, key derivation, decryption and parsing are all exercised.
import test from 'node:test';
import assert from 'node:assert/strict';
import { crypto } from './support';
import { derivePassword, enroll, managementProof, sealSnapshot } from '../src/main/ets/account/account-keys';
import type { AccountKeyBundle } from '../src/main/ets/account/account-keys';
import { CloudVaultReader, AccountClientError, normalizeEmail } from '../src/main/ets/sync/cloud-reader';
import type { JsonRequest, JsonResponse, JsonTransport, PasswordDeriver } from '../src/main/ets/sync/cloud-reader';
import { decodeSyncDocument, encodeSyncDocument } from '../src/main/ets/sync/sync-document';
import { generateTotp } from '../src/main/ets/otp/totp';
import { base64UrlEncode, bytesToHex, utf8Encode } from '../src/main/ets/util/bytes';

const scope = { accountId: '11111111-1111-4111-8111-111111111111', vaultId: '22222222-2222-4222-8222-222222222222' };
const PASSWORD = 'correct horse battery staple';
const EMAIL = 'Alice@Example.com';

function token(): string {
  return base64UrlEncode(crypto.randomBytes(32));
}

function syncDocument(): string {
  return JSON.stringify({
    version: 1,
    vault: {
      version: 1,
      entries: [
        { id: '4f9c7a1e-0000-4000-8000-000000000001', issuer: 'GitHub', account: 'alice', secret: 'GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ', algorithm: 'SHA1', digits: 6, period: 30, groupId: '4f9c7a1e-0000-4000-8000-0000000000aa' },
        { id: '4f9c7a1e-0000-4000-8000-000000000002', issuer: '', account: 'bob', alias: 'Bob work', secret: 'GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ', algorithm: 'SHA256', digits: 8, period: 60 },
      ],
      groups: [{ id: '4f9c7a1e-0000-4000-8000-0000000000aa', name: 'Work', order: 1 }],
    },
    deletedGroups: [],
  });
}

class FakeServer implements JsonTransport {
  readonly log: string[] = [];
  readonly access = token();
  revision = 23;
  epoch = 7;
  generation = '33333333-3333-4333-8333-333333333333';
  headOverride: ((n: number) => object) | null = null;
  private headCalls = 0;
  private readonly bundle: AccountKeyBundle;
  private readonly authentication: string;
  private readonly ciphertext: string;

  constructor() {
    const enrollment = enroll(crypto, scope, PASSWORD);
    this.bundle = enrollment.bundle;
    this.authentication = base64UrlEncode(enrollment.authentication);
    this.root = enrollment.root;
    this.recoveryKey = enrollment.recoveryKey;
    this.proof = bytesToHex(managementProof(crypto, enrollment.root, scope));
    this.ciphertext = base64UrlEncode(sealSnapshot(crypto, enrollment.root, scope, utf8Encode(syncDocument()), this.epoch, this.revision));
  }

  readonly root: Uint8Array;
  readonly recoveryKey: string;
  readonly proof: string;

  private head(): object {
    this.headCalls++;
    if (this.headOverride !== null) {
      return this.headOverride(this.headCalls);
    }
    return { scope, version: { generation: this.generation, epoch: this.epoch, revision: this.revision }, enabled: true, requiresConfirmation: false };
  }

  async send(request: JsonRequest): Promise<JsonResponse> {
    this.log.push(`${request.method} ${request.path}`);
    const json = (body: unknown, status = 200): JsonResponse => ({ status, contentType: 'application/json; charset=utf-8', body: JSON.stringify(body) });
    const authed = request.accessToken === this.access;
    switch (`${request.method} ${request.path}`) {
      case 'POST /v1/auth/parameters':
        assert.equal(JSON.parse(request.body ?? '{}').email, 'alice@example.com'); // normalized before sending
        return json({ scope, password: this.bundle.password });
      case 'POST /v1/auth/password': {
        const body = JSON.parse(request.body ?? '{}');
        if (body.authentication !== this.authentication) {
          return json({ error: 'invalid_credentials' }, 401);
        }
        return json({
          accessToken: this.access, refreshToken: token(), expiresAt: 1, refreshExpiresAt: 2,
          account: { scope, email: 'alice@example.com', nickname: 'Alice', keyRevision: 1 },
        });
      }
      case 'GET /v1/account/keys':
        return authed ? json({ revision: 1, bundle: this.bundle }) : json({ error: 'invalid_credentials' }, 401);
      case 'GET /v1/sync/head':
        return authed ? json(this.head()) : json({ error: 'invalid_credentials' }, 401);
      case 'GET /v1/sync/snapshot':
        return authed ? json({ head: this.head(), ciphertext: this.ciphertext }) : json({ error: 'invalid_credentials' }, 401);
      default:
        return json({ error: 'invalid_request' }, 404);
    }
  }
}

test('password login reads, decrypts and decodes the cloud vault; OTP is generated locally', async () => {
  const server = new FakeServer();
  const reader = new CloudVaultReader(server, crypto);
  const { session, root } = await reader.loginWithPassword(EMAIL, PASSWORD);
  assert.equal(bytesToHex(root), bytesToHex(server.root));
  const snapshot = await reader.read(session, root);
  assert.equal(snapshot.head.version.revision, 23);
  assert.deepEqual(server.log, [
    'POST /v1/auth/parameters', 'POST /v1/auth/password', 'GET /v1/account/keys',
    'GET /v1/sync/head', 'GET /v1/sync/snapshot', 'GET /v1/sync/head',
  ]);
  const [github, bob] = snapshot.document.vault.entries;
  assert.equal(github.issuer, 'GitHub');
  assert.equal(bob.accountAlias, 'Bob work');
  assert.equal(snapshot.document.vault.groups[0].name, 'Work');
  // 20-byte "12345678901234567890" secret at RFC time 59 -> 94287082 (8 digits), 287082 (6 digits).
  assert.equal(generateTotp(github.secret, github.parameters, 59), '287082');
  assert.equal(generateTotp(bob.secret, { ...bob.parameters }, 59).length, 8);
});

test('an injected password deriver (platform worker thread) replaces the inline Argon2id and yields the same login', async () => {
  const server = new FakeServer();
  let calls = 0;
  const deriver: PasswordDeriver = async (scope, parameters, password) => {
    calls += 1;
    await Promise.resolve(); // stands for a thread hop
    return derivePassword(crypto, scope, parameters, password);
  };
  const reader = new CloudVaultReader(server, crypto, deriver);
  const { root } = await reader.loginWithPassword(EMAIL, PASSWORD);
  assert.equal(calls, 1);
  assert.equal(bytesToHex(root), bytesToHex(server.root));
  const failing = new CloudVaultReader(new FakeServer(), crypto, async () => { throw new Error('worker crashed'); });
  await assert.rejects(failing.loginWithPassword(EMAIL, PASSWORD));
});

test('wrong password is rejected by the server without exposing a key; wrong root cannot decrypt', async () => {
  const server = new FakeServer();
  const reader = new CloudVaultReader(server, crypto);
  await assert.rejects(reader.loginWithPassword(EMAIL, 'wrong password 123'), (e: unknown) => e instanceof AccountClientError && e.kind === 'REJECTED' && e.code === 'invalid_credentials');
  const { session } = await reader.loginWithPassword(EMAIL, PASSWORD);
  await assert.rejects(reader.read(session, crypto.randomBytes(32)), /Invalid encrypted data or credentials/);
});

test('a head that changes during the read is rejected (no torn snapshot)', async () => {
  const server = new FakeServer();
  const reader = new CloudVaultReader(server, crypto);
  const { session, root } = await reader.loginWithPassword(EMAIL, PASSWORD);
  server.headOverride = (n: number) => ({
    scope, version: { generation: server.generation, epoch: server.epoch, revision: n >= 3 ? 24 : server.revision }, enabled: true, requiresConfirmation: false,
  });
  await assert.rejects(reader.read(session, root), (e: unknown) => e instanceof AccountClientError && e.kind === 'PROTOCOL');
});

test('disabled, confirmation-required or empty clouds are refused; redirects and wrong content types are protocol errors', async () => {
  const server = new FakeServer();
  const reader = new CloudVaultReader(server, crypto);
  const { session, root } = await reader.loginWithPassword(EMAIL, PASSWORD);
  server.headOverride = () => ({ scope, version: { generation: server.generation, epoch: 7, revision: 0 }, enabled: true, requiresConfirmation: false });
  await assert.rejects(reader.read(session, root), /not available/);
  server.headOverride = () => ({ scope, version: { generation: server.generation, epoch: 7, revision: 5 }, enabled: false, requiresConfirmation: true });
  await assert.rejects(reader.read(session, root), /not available/);
  const redirecting: JsonTransport = { send: async () => ({ status: 302, contentType: 'application/json', body: '{}' }) };
  await assert.rejects(new CloudVaultReader(redirecting, crypto).loginWithPassword(EMAIL, PASSWORD), (e: unknown) => e instanceof AccountClientError && e.kind === 'PROTOCOL');
  const html: JsonTransport = { send: async () => ({ status: 200, contentType: 'text/html', body: '<html/>' }) };
  await assert.rejects(new CloudVaultReader(html, crypto).loginWithPassword(EMAIL, PASSWORD), (e: unknown) => e instanceof AccountClientError && e.kind === 'PROTOCOL');
  const broken: JsonTransport = { send: async () => { throw new Error('socket reset with secret-looking text'); } };
  await assert.rejects(new CloudVaultReader(broken, crypto).loginWithPassword(EMAIL, PASSWORD), (e: unknown) => e instanceof AccountClientError && e.kind === 'NETWORK' && !e.message.includes('secret'));
});

test('a closed reader refuses new work', async () => {
  const server = new FakeServer();
  const reader = new CloudVaultReader(server, crypto);
  reader.close();
  await assert.rejects(reader.loginWithPassword(EMAIL, PASSWORD), /cancelled/);
});

test('sync document decoding is strict and never echoes content', () => {
  const good = utf8Encode(syncDocument());
  assert.equal(decodeSyncDocument(good).vault.entries.length, 2);
  const mutate = (change: (doc: any) => void): Uint8Array => {
    const doc = JSON.parse(syncDocument());
    change(doc);
    return utf8Encode(JSON.stringify(doc));
  };
  const bad: Array<[string, Uint8Array]> = [
    ['unknown top-level key', mutate((d) => { d.extra = 1; })],
    ['unknown entry key', mutate((d) => { d.vault.entries[0].extra = 1; })],
    ['bad version', mutate((d) => { d.version = 2; })],
    ['duplicate token id', mutate((d) => { d.vault.entries[1].id = d.vault.entries[0].id; })],
    ['unknown group reference', mutate((d) => { d.vault.entries[0].groupId = '4f9c7a1e-0000-4000-8000-0000000000bb'; })],
    // 26 chars = 16 bytes + 2 trailing bits; a final 'B' leaves non-zero bits.
    ['non-canonical base32 secret', mutate((d) => { d.vault.entries[0].secret = 'GEZDGNBVGY3TQOJQGEZDGNBVGB'; })],
    ['short secret', mutate((d) => { d.vault.entries[0].secret = 'MZXW6YTB'; })],
    ['bad digits', mutate((d) => { d.vault.entries[0].digits = 7; })],
    ['control char in label', mutate((d) => { d.vault.entries[0].account = 'a\u0007b'; })],
    ['deleted group still live', mutate((d) => { d.deletedGroups = ['4f9c7a1e-0000-4000-8000-0000000000aa']; })],
    ['deletions with version 1', mutate((d) => { d.vault.deletions = [{ tokenId: '4f9c7a1e-0000-4000-8000-000000000009', operationId: '4f9c7a1e-0000-4000-8000-00000000000a', deletedAtMillis: 1 }]; })],
    ['invalid JSON', utf8Encode('{"version":')],
  ];
  for (const [name, bytes] of bad) {
    assert.throws(() => decodeSyncDocument(bytes), (e: unknown) => e instanceof Error && e.message === 'Invalid sync document', name);
  }
});

test('local cache encoding round-trips through the strict decoder', () => {
  const original = decodeSyncDocument(utf8Encode(syncDocument()));
  const encoded = encodeSyncDocument(original);
  const again = decodeSyncDocument(encoded);
  assert.deepEqual(again.vault.groups, original.vault.groups);
  assert.equal(again.vault.entries.length, 2);
  for (let i = 0; i < 2; i++) {
    const a = original.vault.entries[i];
    const b = again.vault.entries[i];
    assert.equal(bytesToHex(a.secret), bytesToHex(b.secret));
    assert.deepEqual({ ...a, secret: null }, { ...b, secret: null });
  }
  assert.deepEqual(again.deletedGroups, []);
});

test('email normalisation mirrors the server rules', () => {
  assert.equal(normalizeEmail('  Alice.B+tag@Example.COM '), 'alice.b+tag@example.com');
  for (const bad of ['no-at', 'a@@b.com', '.a@b.com', 'a..b@b.com', 'a@b', 'a@-b.com', 'x'.repeat(65) + '@b.com', 'a b@c.com']) {
    assert.throws(() => normalizeEmail(bad), bad);
  }
});
