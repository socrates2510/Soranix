// The parts of Electron the desktop main process uses, for the same code running in the page on
// Android. Hidden windows are native WebViews (SxWeb.java); the main window is this page.
import { Sx, nativeInfo } from '../native.js';

// ------------------------------------------------------------------ small event emitter
class Emitter {
  constructor() { this._ls = {}; }
  on(ev, f) { (this._ls[ev] ||= []).push(f); return this; }
  once(ev, f) { const g = (...a) => { this.removeListener(ev, g); f(...a); }; g._f = f; return this.on(ev, g); }
  removeListener(ev, f) { const l = this._ls[ev]; if (l) this._ls[ev] = l.filter(x => x !== f && x._f !== f); return this; }
  off(ev, f) { return this.removeListener(ev, f); }
  emit(ev, ...a) { for (const f of [...(this._ls[ev] || [])]) { try { f(...a); } catch (e) { console.error(e); } } return !!this._ls[ev]?.length; }
}

// ------------------------------------------------------------------ ipcMain: handlers the page calls
const handlers = new Map(), listeners = new Map();
export const ipcMain = {
  handle(ch, fn) { handlers.set(ch, fn); },
  removeHandler(ch) { handlers.delete(ch); },
  on(ch, fn) { listeners.set(ch, fn); },
};
const sender = { send: (ch, ...a) => pageSend(ch, ...a) };
export async function invoke(ch, ...args) {
  const fn = handlers.get(ch);
  if (!fn) throw new Error(`No handler registered for '${ch}'`);
  try { return await fn({ sender }, ...args); }
  catch (e) { throw new Error(`Error invoking remote method '${ch}': ${e instanceof Error ? `${e.name}: ${e.message}` : e}`); }
}
export function send(ch, ...args) { const fn = listeners.get(ch); if (fn) try { fn({ sender }, ...args); } catch (e) { console.error(e); } }

// main -> page messages (win.webContents.send)
const pageLs = new Map();
export const onPage = (ch, cb) => { (pageLs.get(ch) || pageLs.set(ch, []).get(ch)).push(cb); };
export function pageSend(ch, ...a) { for (const cb of pageLs.get(ch) || []) { try { cb({}, ...a); } catch (e) { console.error(e); } } }

// ------------------------------------------------------------------ sessions (all WebViews share one cookie store;
// a "partition" here is the group of sites its window uses, for clearing and watching cookies)
const SITES = {
  'persist:ytm': ['https://music.youtube.com', 'https://www.youtube.com', 'https://youtube.com', 'https://accounts.google.com', 'https://www.google.com', 'https://google.com', 'https://accounts.youtube.com'],
  'persist:sc': ['https://soundcloud.com', 'https://api-v2.soundcloud.com', 'https://secure.soundcloud.com', 'https://api-auth.soundcloud.com', 'https://m.soundcloud.com'],
  '': ['https://open.spotify.com', 'https://accounts.spotify.com', 'https://www.spotify.com', 'https://spotify.com'],
};
const hostOf = u => { try { return new URL(u).hostname; } catch { return ''; } };
class Cookies extends Emitter {
  constructor(part) { super(); this.part = part; this.seen = null; this.timer = 0; }
  async get(f = {}) {
    const urls = f.url ? [f.url] : SITES[this.part] || [];
    const out = [];
    for (const url of urls) {
      const { cookies } = await Sx.cookiesGet({ url });
      for (const c of cookies) if (!f.name || c.name === f.name) out.push({ name: c.name, value: c.value, domain: hostOf(url).replace(/^www\./, ''), path: '/', secure: true, httpOnly: false, session: false });
    }
    return out;
  }
  async set(c) {
    let s = `${c.name}=${c.value}; Path=${c.path || '/'}`;
    if (c.domain) s += `; Domain=${c.domain}`;
    if (c.secure) s += '; Secure';
    if (c.httpOnly) s += '; HttpOnly';
    if (c.expirationDate) s += `; Expires=${new Date(c.expirationDate * 1000).toUTCString()}`;
    if (c.sameSite === 'no_restriction') s += '; SameSite=None';
    await Sx.cookiesSet({ url: c.url, cookie: s });
  }
  async remove(url, name) { await Sx.cookiesRemove({ url, name }); }
  async flushStore() {}
  // Electron tells about every cookie change; here they're compared every second while someone listens
  on(ev, f) {
    super.on(ev, f);
    if (ev === 'changed' && !this.timer) {
      const snap = async () => { const m = new Map(); for (const c of await this.get()) m.set(c.domain + '|' + c.name, c); return m; };
      snap().then(m => { this.seen = m; });
      this.timer = setInterval(async () => {
        if (!this._ls.changed?.length) { clearInterval(this.timer); this.timer = 0; return; }
        const now = await snap(), was = this.seen || new Map();
        this.seen = now;
        for (const [k, c] of now) if (was.get(k)?.value !== c.value) this.emit('changed', {}, c, 'explicit', false);
        for (const [k, c] of was) if (!now.has(k)) this.emit('changed', {}, c, 'explicit', true);
      }, 1000);
    }
    return this;
  }
}
class Session {
  constructor(part) {
    this.part = part; this.ua = ''; this.cookies = new Cookies(part);
    const noop = () => {};
    this.webRequest = { onBeforeRequest: noop, onBeforeSendHeaders: noop, onHeadersReceived: noop, onCompleted: noop, onErrorOccurred: noop };
  }
  setUserAgent(ua) { this.ua = ua; }
  getUserAgent() { return this.ua || navigator.userAgent; }
  async clearStorageData(o = {}) {
    if (o.storages && !o.storages.some(s => s === 'cookies' || s === 'localstorage')) return;   // (service workers: none are kept)
    await Sx.storageClear({ urls: o.origin ? [o.origin] : SITES[this.part] || [] });
  }
  async clearCache() {}
  setPermissionRequestHandler() {} setPermissionCheckHandler() {} setDisplayMediaRequestHandler() {}
}
const sessions = new Map();
const fromPartition = p => sessions.get(p) || sessions.set(p, new Session(p)).get(p);
export const session = { fromPartition, get defaultSession() { return fromPartition(''); } };

// ------------------------------------------------------------------ hidden windows
// What each window may skip while nobody looks at it (the desktop code's webRequest filters,
// which can't run per request here): service workers always; trackers and pictures while hidden.
const RULES = {
  ytm: { block: '^https://music\\.youtube\\.com/sw\\.js', blockHidden: 'doubleclick\\.net|googlesyndication\\.com|googleadservices\\.com|google-analytics\\.com|googletagmanager\\.com|/pagead/|/ptracking|/api/stats/(ads|qoe|atr)|/youtubei/v1/log_event|play\\.google\\.com/log|^https://(i\\.ytimg\\.com|yt3\\.ggpht\\.com|lh3\\.googleusercontent\\.com|yt3\\.googleusercontent\\.com)/' },
  spw: { block: '^https://open\\.spotify\\.com/service-worker\\.js', blockHidden: '^https://(?:www\\.)?(?:google\\.com/recaptcha|gstatic\\.com/recaptcha|recaptcha\\.net)/|^https://[^/]*(?:googletagmanager\\.com|google-analytics\\.com|doubleclick\\.net|googlesyndication\\.com|hotjar\\.com|sentry\\.io)/|^https://(i\\.scdn\\.co|mosaic\\.scdn\\.co|image-cdn-[a-z]+\\.spotifycdn\\.com|encore\\.scdn\\.co/fonts)/', popupHosts: '(^|\\.)(spotify\\.com|google\\.com|gstatic\\.com|facebook\\.com|fbcdn\\.net|apple\\.com|icloud\\.com|recaptcha\\.net)$' },
  sc: { block: '^https://(www\\.)?soundcloud\\.com/service-worker\\.js', popupHosts: '(^|\\.)(soundcloud\\.com|google\\.com|gstatic\\.com|youtube\\.com|apple\\.com|icloud\\.com|facebook\\.com|fbcdn\\.net|recaptcha\\.net)$' },
  login: { catchPrefix: 'http://127.0.0.1:8888', popupHosts: '(^|\\.)(spotify\\.com|google\\.com|gstatic\\.com|facebook\\.com|fbcdn\\.net|apple\\.com|icloud\\.com|recaptcha\\.net)$' },
};
// the desktop preloads (they use Electron's webFrame) run as page scripts at document start
let PRELOADS = {};
export const setPreloads = p => { PRELOADS = p; };

let nextId = 1;
const windows = new Map();
Sx.addListener('web', d => windows.get(d.id)?._native(d));

class WebContents extends Emitter {
  constructor(win, part) { super(); this.win = win; this.id = nextId++; this.session = fromPartition(part); this._url = ''; this._loading = false; this.ua = ''; this.mainFrame = { url: '', framesInSubtree: [] }; }
  loadURL(url) { this.win._ensure(); this._url = String(url); this._loading = true; this.win._q(() => Sx.webLoad({ id: this.win._id, url: String(url) })); return Promise.resolve(); }
  getURL() { return this._url; }
  isLoading() { return this._loading; }
  isDestroyed() { return this.win.isDestroyed(); }
  isCrashed() { return false; }
  reload() { this._loading = true; this.win._q(() => Sx.webReload({ id: this.win._id })); }
  setUserAgent(ua) { this.ua = ua; }
  getUserAgent() { return this.ua || this.session.getUserAgent(); }
  setAudioMuted() {} setWindowOpenHandler() {} setZoomFactor() {} focus() {} openDevTools() {}
  send() {}
  async executeJavaScript(js) {
    this.win._ensure();
    js = String(js);
    // an expression (awaited there) or statements (their value)? This page can try it: it has no CSP.
    let expr = true; try { new Function('return (\n' + js + '\n)'); } catch { expr = false; }
    const r = await this.win._q(() => Sx.webExec({ id: this.win._id, js, expr }));
    return r?.v ?? null;
  }
  stop() {}
}

export class BrowserWindow extends Emitter {
  constructor(o = {}) {
    super();
    this._o = o;
    const part = o.webPreferences?.session?.part ?? o.webPreferences?.partition ?? '';
    this.webContents = new WebContents(this, part);
    this._id = 'w' + this.webContents.id;
    this._shown = false; this._dead = false; this._made = false; this._chain = Promise.resolve();
    this._title = o.title || '';
    this._kind = String(o.webPreferences?.preload || '').includes('ytm-preload') ? 'ytm' : String(o.webPreferences?.preload || '').includes('spw-preload') ? 'spw' : part === 'persist:sc' ? 'sc' : 'login';
    windows.set(this._id, this);
  }
  static fromWebContents(wc) { return wc?.win || null; }
  static getAllWindows() { return [...windows.values()]; }
  _q(f) { const p = this._chain.then(() => { if (this._dead) throw new Error('Object has been destroyed'); return f(); }); this._chain = p.catch(() => {}); return p; }
  _ensure() {
    if (this._made || this._dead) return;
    this._made = true;
    const r = RULES[this._kind] || {};
    const preload = [];
    if (this._kind === 'ytm' && PRELOADS.ytm) preload.push(PRELOADS.ytm);
    if (this._kind === 'spw' && PRELOADS.spw) preload.push(PRELOADS.spw);
    const ua = this.webContents.ua || this.webContents.session.ua || DESKTOP_UA;
    this._q(() => Sx.webCreate({ id: this._id, ua, preload, ...r }));
  }
  _native(d) {
    const wc = this.webContents;
    switch (d.type) {
      case 'did-start-loading': wc._loading = true; wc._url = d.url; break;
      case 'did-navigate': wc._url = d.url; wc.mainFrame.url = d.url; wc.emit('did-navigate', {}, d.url); break;
      case 'did-navigate-in-page': wc._url = d.url; wc.mainFrame.url = d.url; wc.emit('did-navigate-in-page', {}, d.url, true); break;
      case 'dom-ready': wc.emit('dom-ready', {}); break;
      case 'did-finish-load': wc._loading = false; wc._url = d.url; wc.emit('did-finish-load', {}); wc.emit('did-frame-finish-load', {}, true); break;
      case 'will-navigate': {
        let stopped = false;
        const ev = { preventDefault() { stopped = true; }, url: d.url };
        wc.emit('will-redirect', ev, d.url); if (!stopped) wc.emit('will-navigate', ev, d.url);
        if (!stopped) this.loadURL(d.url);
        break;
      }
      case 'close-request': this.close(); break;
      case 'gone': this._made = false; wc._loading = false; wc._url = ''; break;
    }
  }
  loadURL(u) { return this.webContents.loadURL(u); }
  show() { this._ensure(); this._shown = true; this._q(() => Sx.webShow({ id: this._id, title: this._title.replace(/^Soranix - /, '') })); this.emit('show'); }
  focus() {}
  hide() { if (!this._shown) return; this._shown = false; this._q(() => Sx.webHide({ id: this._id })); this.emit('hide'); }
  isVisible() { return this._shown; }
  isMinimized() { return false; }
  isDestroyed() { return this._dead; }
  setTitle(t) { this._title = String(t); if (this._shown) this._q(() => Sx.webShow({ id: this._id, title: this._title.replace(/^Soranix - /, '') })); }
  getTitle() { return this._title; }
  close() {
    let stopped = false;
    this.emit('close', { preventDefault() { stopped = true; } });
    if (!stopped) this.destroy();
  }
  destroy() {
    if (this._dead) return;
    if (this._shown) { this._shown = false; this.emit('hide'); }
    this._dead = true; windows.delete(this._id);
    if (this._made) Sx.webDestroy({ id: this._id }).catch(() => {});
    this.emit('closed');
  }
  setMenu() {} setBounds() {} getBounds() { return { x: 0, y: 0, width: innerWidth, height: innerHeight }; } center() {} restore() {} minimize() {} setAlwaysOnTop() {} setSkipTaskbar() {}
}
export const DESKTOP_UA = navigator.userAgent.replace(/\s*SoranixAndroid\s*$/, '');

// ------------------------------------------------------------------ the rest
const appEm = new Emitter();
export const app = {
  on: (e, f) => { appEm.on(e, f); return app; }, once: (e, f) => { appEm.once(e, f); return app; },
  getPath(name) {
    const i = nativeInfo();
    return ({ userData: i.userData, appData: i.userData, music: i.music, downloads: i.downloads, home: i.home, temp: i.temp, documents: i.home })[name] || i.userData;
  },
  getVersion: () => globalThis.__SORANIX_VERSION || '1.0.0',
  isPackaged: true,
  getName: () => 'Soranix',
  quit() {}, exit() {}, relaunch() {},
  setAsDefaultProtocolClient: () => false, removeAsDefaultProtocolClient: () => false, isDefaultProtocolClient: () => false,
  getLoginItemSettings: () => ({ openAtLogin: false }), setLoginItemSettings() {},
  whenReady: () => Promise.resolve(),
  commandLine: { hasSwitch: () => false, appendSwitch() {} },
};

export const shell = {
  openExternal: async url => { await Sx.openExternal({ url: String(url) }); },
  openPath: async () => { Sx.toast({ text: 'Not available on Android' }); return ''; },
  showItemInFolder: () => { Sx.toast({ text: 'Not available on Android' }); },
};

// file pickers: Android's own, answered as file paths (the local player reads them directly)
export const dialog = {
  async showOpenDialog(_w, o = {}) {
    const props = o.properties || (_w && _w.properties) || [];
    const folder = props.includes('openDirectory');
    await Sx.allFiles({ ask: true });
    const exts = (o.filters || []).flatMap(f => f.extensions || []);
    const type = exts.includes('wsz') || exts.includes('json') || exts.includes('*') && !exts.includes('mp3') ? '*/*' : 'audio/*';
    const r = await Sx.pick({ folder, multiple: props.includes('multiSelections'), type });
    return { canceled: !r.paths.length, filePaths: r.paths };
  },
  async showSaveDialog() { return { canceled: true }; },
  async showMessageBox() { return { response: 0 }; },
  showErrorBox(t, m) { Sx.toast({ text: `${t}: ${m}` }); },
};

export const safeStorage = { isEncryptionAvailable: () => false, encryptString: s => s, decryptString: b => String(b) };
export class Notification extends Emitter { static isSupported() { return false; } show() {} close() {} }
export const webFrameMain = { fromId: () => null };
export const nativeImage = { createFromPath: () => ({ isEmpty: () => true }), createEmpty: () => ({ isEmpty: () => true }) };
export const clipboard = { readText: () => '', writeText: t => navigator.clipboard?.writeText(t) };
export const screen = { getAllDisplays: () => [], getPrimaryDisplay: () => ({ id: 1, workArea: { x: 0, y: 0, width: innerWidth, height: innerHeight }, bounds: { x: 0, y: 0, width: innerWidth, height: innerHeight }, scaleFactor: devicePixelRatio }), on() {} };
export const Menu = { setApplicationMenu() {}, buildFromTemplate: () => ({ popup() {} }) };
export class Tray extends Emitter { setToolTip() {} setContextMenu() {} destroy() {} }
export const components = { whenReady: async () => {} };
export const contextBridge = { exposeInMainWorld: (k, v) => { window[k] = v; } };

export default { ipcMain, session, BrowserWindow, app, shell, dialog, safeStorage, Notification, webFrameMain, nativeImage, clipboard, screen, Menu, Tray, components, contextBridge };
