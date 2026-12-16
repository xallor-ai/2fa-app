import { http } from '@kit.NetworkKit';
import { AccountClientError, JsonRequest, JsonResponse, JsonTransport, normalizeAccountOrigin } from 'xallor_core';

const CONNECT_TIMEOUT_MILLIS = 15000;
const READ_TIMEOUT_MILLIS = 30000;

/**
 * Transport port: HTTPS to one fixed origin only. Redirects are disabled (3xx is surfaced to the core,
 * which treats it as a protocol error), caching is off, and the response size is bounded by the
 * platform. URLs, headers and bodies are never logged.
 *
 * Limitation: `maxRedirects` is honoured from API 23; on older systems the stack may follow redirects.
 */
export class HttpsTransport implements JsonTransport {
  private readonly origin: string;

  constructor(origin: string) {
    this.origin = normalizeAccountOrigin(origin);
  }

  async send(request: JsonRequest): Promise<JsonResponse> {
    if (!request.path.startsWith('/') || request.path.startsWith('//') || request.path.includes('\\') ||
      request.path.includes('@') || request.path.includes('#')) {
      throw new AccountClientError('PROTOCOL');
    }
    let method: http.RequestMethod;
    if (request.method === 'GET') {
      method = http.RequestMethod.GET;
    } else if (request.method === 'POST') {
      method = http.RequestMethod.POST;
    } else if (request.method === 'PUT') {
      method = http.RequestMethod.PUT;
    } else {
      throw new AccountClientError('PROTOCOL'); // this client never writes with other verbs
    }
    const headers: Record<string, string> = {};
    headers['Accept'] = 'application/json';
    if (request.body !== null) {
      headers['Content-Type'] = 'application/json';
    }
    if (request.accessToken !== null) {
      headers['Authorization'] = `Bearer ${request.accessToken}`;
    }
    const options: http.HttpRequestOptions = {
      method: method,
      header: headers,
      expectDataType: http.HttpDataType.STRING,
      usingCache: false,
      connectTimeout: CONNECT_TIMEOUT_MILLIS,
      readTimeout: READ_TIMEOUT_MILLIS,
      maxLimit: request.maxResponseBytes,
      maxRedirects: 0,
    };
    if (request.body !== null) {
      options.extraData = request.body;
    }
    const client = http.createHttp();
    try {
      const response = await client.request(this.origin + request.path, options);
      if (typeof response.result !== 'string' || response.result.length > request.maxResponseBytes) {
        throw new AccountClientError('PROTOCOL');
      }
      return { status: response.responseCode, contentType: HttpsTransport.contentType(response.header), body: response.result };
    } catch (error) {
      if (error instanceof AccountClientError) {
        throw error;
      }
      throw new AccountClientError('NETWORK');
    } finally {
      client.destroy();
    }
  }

  private static contentType(header: Object): string | null {
    const fields = header as Record<string, string | string[]>;
    for (const key of Object.keys(fields)) {
      if (key.toLowerCase() === 'content-type') {
        const value = fields[key];
        return typeof value === 'string' ? value : value.length > 0 ? value[0] : null;
      }
    }
    return null;
  }
}
