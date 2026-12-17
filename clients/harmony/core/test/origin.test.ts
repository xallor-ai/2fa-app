import test from 'node:test';
import assert from 'node:assert/strict';
import { normalizeAccountOrigin } from '../src/main/ets/sync/origin';

test('valid HTTPS origins normalise to scheme://host[:port]', () => {
  assert.equal(normalizeAccountOrigin('https://Account.Example.com'), 'https://account.example.com');
  assert.equal(normalizeAccountOrigin(' https://account.example.com/ '), 'https://account.example.com');
  assert.equal(normalizeAccountOrigin('https://account.example.com:443'), 'https://account.example.com');
  assert.equal(normalizeAccountOrigin('https://account.example.com:8443'), 'https://account.example.com:8443');
  assert.equal(normalizeAccountOrigin('https://localhost:8443'), 'https://localhost:8443');
  assert.equal(normalizeAccountOrigin('https://192.0.2.7'), 'https://192.0.2.7');
});

test('anything that is not a bare HTTPS origin is rejected', () => {
  for (const bad of [
    '', ' ', 'account.example.com', 'http://account.example.com', 'ftp://a.example.com', 'https://', 'https://user@a.example.com',
    'https://user:pw@a.example.com', 'https://a.example.com/path', 'https://a.example.com/?q=1', 'https://a.example.com#x',
    'https://a.example.com:0', 'https://a.example.com:65536', 'https://a.example.com:0443', 'https://a.example.com:', 'https://-a.example.com',
    'https://a..example.com', 'https://a.example.com.:443', 'https://a b.example.com', 'https://[::1]', 'https://a.example.com\\evil.com',
    'https://' + 'a'.repeat(64) + '.example.com', 'https://a.example.com/\nx', 'x'.repeat(300),
  ]) {
    assert.throws(() => normalizeAccountOrigin(bad), /Invalid service address/, JSON.stringify(bad));
  }
});
