// Node's fs, synchronously, over the native file system (SxFs.java). Paths under /app are the
// bundled page files (read only).
import { Buffer } from 'buffer';
import { fsCall } from '../native.js';

const enc = o => (typeof o === 'string' ? o : o?.encoding) || null;
const toBuf = b64 => Buffer.from(b64, 'base64');

export function readFileSync(p, o) {
  const e = enc(o);
  if (e === 'utf8' || e === 'utf-8') return fsCall('readFile', { p: String(p), enc: 'utf8' });
  const b = toBuf(fsCall('readFile', { p: String(p), enc: 'base64' }));
  return e ? b.toString(e) : b;
}
function write(p, data, append) {
  if (typeof data === 'string') return fsCall('writeFile', { p: String(p), data, enc: 'utf8', append });
  const b = Buffer.isBuffer(data) ? data : Buffer.from(data.buffer ? new Uint8Array(data.buffer, data.byteOffset, data.byteLength) : data);
  return fsCall('writeFile', { p: String(p), data: b.toString('base64'), enc: 'base64', append });
}
export const writeFileSync = (p, data) => { write(p, data, false); };
export const appendFileSync = (p, data) => { write(p, data, true); };
export const existsSync = p => { try { return !!fsCall('exists', { p: String(p) }); } catch { return false; } };
class Stats {
  constructor(s) { Object.assign(this, { size: s.size, mtimeMs: s.mtimeMs, mtime: new Date(s.mtimeMs) }); this._f = !!s.file; this._d = !!s.dir; }
  isFile() { return this._f; } isDirectory() { return this._d; } isSymbolicLink() { return false; }
}
export const statSync = (p, o) => {
  try { return new Stats(fsCall('stat', { p: String(p) })); }
  catch (e) { if (o?.throwIfNoEntry === false) return undefined; throw e; }
};
export const lstatSync = statSync;
class Dirent { constructor(n, d) { this.name = n; this._d = d; } isDirectory() { return this._d; } isFile() { return !this._d; } isSymbolicLink() { return false; } }
export const readdirSync = (p, o) => {
  const l = fsCall('readdir', { p: String(p) });
  return o?.withFileTypes ? l.map(e => new Dirent(e.n, e.d)) : l.map(e => e.n);
};
export const mkdirSync = (p, o) => { fsCall('mkdir', { p: String(p), recursive: !!o?.recursive }); };
export const mkdtempSync = prefix => { const p = prefix + Math.random().toString(36).slice(2, 8); mkdirSync(p, { recursive: true }); return p; };
export const rmSync = (p, o) => { fsCall('rm', { p: String(p), recursive: !!o?.recursive, force: !!o?.force }); };
export const unlinkSync = p => rmSync(p);
export const renameSync = (a, b) => { fsCall('rename', { a: String(a), b: String(b) }); };
export const copyFileSync = (a, b) => { fsCall('copy', { a: String(a), b: String(b) }); };
export const chmodSync = () => {};
// file handles: only reading (the tag reader reads pieces of music files)
const fds = new Map(); let nextFd = 10;
export const openSync = (p, flags = 'r') => {
  if (!/^r/.test(flags)) throw new Error('only reading is supported');
  statSync(p);
  const fd = nextFd++; fds.set(fd, String(p)); return fd;
};
export const closeSync = fd => { fds.delete(fd); };
export const fstatSync = fd => statSync(fds.get(fd));
export const readSync = (fd, buf, off, len, pos) => {
  const p = fds.get(fd); if (!p) throw new Error('EBADF');
  const b = toBuf(fsCall('read', { p, pos: pos ?? 0, len }));
  buf.set(b, off);
  return b.length;
};
// folders aren't watched on Android (Rescan picks up changes)
export const watch = () => ({ on() { return this; }, close() {} });
export const createReadStream = () => { throw new Error('not on Android'); };
export const createWriteStream = () => { throw new Error('not on Android'); };
export const promises = {
  readFile: async (p, o) => readFileSync(p, o), writeFile: async (p, d) => writeFileSync(p, d),
  mkdir: async (p, o) => mkdirSync(p, o), rm: async (p, o) => rmSync(p, o), stat: async p => statSync(p), readdir: async (p, o) => readdirSync(p, o),
};
export default { readFileSync, writeFileSync, appendFileSync, existsSync, statSync, lstatSync, readdirSync, mkdirSync, mkdtempSync, rmSync, unlinkSync, renameSync, copyFileSync, chmodSync, openSync, closeSync, fstatSync, readSync, watch, createReadStream, createWriteStream, promises };
