// The account service origin the client talks to. HTTPS only, no credentials, path, query or fragment:
// every request path is appended by the transport, so a configured value can never redirect a
// bearer token to an unexpected path or scheme.
import { ensure } from '../util/bytes';

const ORIGIN = /^https:\/\/([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*)(:([0-9]{1,5}))?\/?$/;

/** Returns `https://host[:port]` in lower case, or throws. */
export function normalizeAccountOrigin(input: string): string {
  const text = input.trim().toLowerCase();
  ensure(text.length > 0 && text.length <= 255, 'Invalid service address');
  const match = ORIGIN.exec(text);
  ensure(match !== null, 'Invalid service address');
  const host = (match as RegExpExecArray)[1];
  const port = (match as RegExpExecArray)[6];
  ensure(host.length <= 253, 'Invalid service address');
  if (port !== undefined) {
    const value = Number(port);
    ensure(value >= 1 && value <= 65535 && String(value) === port, 'Invalid service address');
    return value === 443 ? `https://${host}` : `https://${host}:${port}`;
  }
  return `https://${host}`;
}
