// The bits of Node's crypto the desktop code uses: md5 / sha1 / sha256 hashes, random bytes, UUIDs.
import { Buffer } from 'buffer';
import { md5, sha1 } from '@noble/hashes/legacy.js';
import { sha256, sha512 } from '@noble/hashes/sha2.js';
import { hmac } from '@noble/hashes/hmac.js';

const ALGS = { md5, sha1, sha256, sha512 };
const bytes = (d, e) => (typeof d === 'string' ? (e === 'hex' || e === 'base64' ? Buffer.from(d, e) : new TextEncoder().encode(d)) : new Uint8Array(d.buffer ? d.buffer.slice(d.byteOffset, d.byteOffset + d.byteLength) : d));
class Hash {
  constructor(h) { this.h = h; }
  update(d, e) { this.h.update(bytes(d, e)); return this; }
  copy() { return new Hash(this.h.clone()); }
  digest(e) { const b = Buffer.from(this.h.digest()); return e ? b.toString(e) : b; }
}
export const createHash = alg => {
  const f = ALGS[String(alg).toLowerCase()]; if (!f) throw new Error('hash not available: ' + alg);
  return new Hash(f.create());
};
export const createHmac = (alg, key) => {
  const f = ALGS[String(alg).toLowerCase()]; if (!f) throw new Error('hash not available: ' + alg);
  return new Hash(hmac.create(f, bytes(key)));
};
export const randomBytes = n => { const b = Buffer.alloc(n); crypto.getRandomValues(b); return b; };
export const randomUUID = () => crypto.randomUUID();
export const timingSafeEqual = (a, b) => a.length === b.length && a.every((x, i) => x === b[i]);
export default { createHash, createHmac, randomBytes, randomUUID, timingSafeEqual };
