// Node's fetch for the desktop code (as the main process had it): no CORS, any headers (Cookie,
// Origin, Referer, User-Agent), Set-Cookie readable. Asked natively (SxPlugin.http).
import { Buffer } from 'buffer';
import { Sx } from './native.js';

class NHeaders {
  constructor(pairs) { this.p = pairs.map(([k, v]) => [String(k).toLowerCase(), String(v)]); }
  get(k) { const l = this.p.filter(([n]) => n === String(k).toLowerCase()).map(([, v]) => v); return l.length ? l.join(', ') : null; }
  has(k) { return this.get(k) !== null; }
  getSetCookie() { return this.p.filter(([n]) => n === 'set-cookie').map(([, v]) => v); }
  forEach(f) { for (const [k, v] of this.p) f(v, k, this); }
  entries() { return this.p[Symbol.iterator](); }
  [Symbol.iterator]() { return this.p[Symbol.iterator](); }
}

class NResponse {
  constructor(r) {
    this.status = r.status; this.statusText = r.statusText || ''; this.ok = r.status >= 200 && r.status < 300;
    this.url = r.url; this.headers = new NHeaders(r.headers || []); this.redirected = false;
    this._b = Buffer.from(r.body || '', 'base64'); this.bodyUsed = false;
  }
  async text() { this.bodyUsed = true; return this._b.toString('utf8'); }
  async json() { return JSON.parse(await this.text()); }
  async arrayBuffer() { this.bodyUsed = true; return this._b.buffer.slice(this._b.byteOffset, this._b.byteOffset + this._b.byteLength); }
  async blob() { return new Blob([this._b], { type: this.headers.get('content-type') || '' }); }
  get body() {
    const b = this._b;
    return new ReadableStream({ start(c) { c.enqueue(new Uint8Array(b)); c.close(); } });
  }
  clone() { const n = Object.create(NResponse.prototype); Object.assign(n, this); return n; }
}

function headerObject(h) {
  const o = {};
  if (!h) return o;
  if (typeof h.forEach === 'function' && !Array.isArray(h)) h.forEach((v, k) => { o[k] = v; });
  else if (Array.isArray(h)) for (const [k, v] of h) o[k] = v;
  else for (const k of Object.keys(h)) if (h[k] != null) o[k] = String(h[k]);
  return o;
}

export async function nfetch(input, init = {}) {
  const url = String(input?.url || input);
  if (!/^https?:/i.test(url)) return window.fetch(input, init);
  const headers = headerObject(init.headers || input?.headers);
  let body = init.body, bodyEnc = '';
  if (body instanceof URLSearchParams) { body = body.toString(); if (!Object.keys(headers).some(k => k.toLowerCase() === 'content-type')) headers['Content-Type'] = 'application/x-www-form-urlencoded;charset=UTF-8'; }
  else if (body instanceof ArrayBuffer || ArrayBuffer.isView(body)) { body = Buffer.from(body.buffer ? new Uint8Array(body.buffer, body.byteOffset, body.byteLength) : body).toString('base64'); bodyEnc = 'base64'; }
  else if (body != null && typeof body !== 'string') body = String(body);
  const signal = init.signal;
  if (signal?.aborted) throw new DOMException('This operation was aborted', 'AbortError');
  const req = Sx.http({ url, method: (init.method || 'GET').toUpperCase(), headers, body: body ?? undefined, bodyEnc, redirect: init.redirect || 'follow', timeout: 60000 });
  const r = await (signal ? Promise.race([req, new Promise((_, rej) => signal.addEventListener('abort', () => rej(signal.reason || new DOMException('This operation was aborted', 'AbortError')), { once: true }))]) : req)
    .catch(e => { if (e?.name === 'AbortError' || e?.name === 'TimeoutError') throw e; throw new TypeError('fetch failed: ' + (e?.message || e)); });
  return new NResponse(r);
}
