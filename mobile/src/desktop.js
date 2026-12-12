// Soranix for Android: window.desktop, as preload.js gives it to the page on the desktop, built
// on the desktop main process's own code (main.js's service sections, navidrome-main.js,
// plex-main.js, local-tags.js), which runs here in the page over the native bridge.
import { Sx, fsCall } from './native.js';
import { ipcMain, invoke, send, onPage, pageSend, BrowserWindow, setPreloads, DESKTOP_UA } from './shim/electron.js';
import * as fs from './shim/fs.js';
import { setupMedia } from './media.js';
import { setupMobile } from './mobile.js';
import runMain from '../gen/main-sections.js';

const ROOT = '/app';
const read = f => fs.readFileSync(ROOT + '/' + f, 'utf8');
// the desktop preloads (what they give webFrame.executeJavaScript, taken out at build time) run as page scripts
setPreloads({ ytm: read('preload-ytm.js'), spw: read('preload-spw.js') });

// the main window (this page), as the desktop code sees it
const win = {
  isDestroyed: () => false, isVisible: () => !document.hidden, isMinimized: () => false,
  focus() {}, show() {}, hide() {}, restore() {},
  loadURL: url => { location.href = url; },
  webContents: { send: (ch, ...a) => pageSend(ch, ...a), isCrashed: () => false, on() {}, getURL: () => location.href },
};

// the equalizer goes into the YouTube Music page each time it loads (and this page: Soranix's own players)
const EQ_CODE = read('eq-frame.js');
let eqWant = null;
const eqViews = new Set();
const eqJs = () => EQ_CODE + (eqWant ? `;window.__sxEq.set(${JSON.stringify(eqWant)})` : '');
function eqWatch(wc) {
  eqViews.add(wc);
  wc.on('did-finish-load', () => { if (eqWant) wc.executeJavaScript(eqJs()).catch(() => {}); });
}
function eqHere() { try { (0, eval)(eqJs()); } catch (e) { console.warn('eq', e); } }
ipcMain.handle('eq', (_e, s) => {
  eqWant = { on: !!s?.on, pre: Math.max(-12, Math.min(12, +s?.pre || 0)), bands: Array.from({ length: 10 }, (_, i) => Math.max(-12, Math.min(12, +s?.bands?.[i] || 0))) };
  eqHere();
  for (const wc of eqViews) if (!wc.isDestroyed()) wc.executeJavaScript(eqJs()).catch(() => {});
  return true;
});
ipcMain.handle('audio-stats', async () => null);

// the services: the same code as main.js on the desktop
const ready = runMain({
  win, host: null, ROOT, ICON: '', IS_WIN: false, IS_MAC: false, IS_LINUX: true,
  PORTED: { linkWatch: () => false, spotifyLinks: () => false, onMix() {} },
  openLink: url => Sx.openExternal({ url: String(url) }),
  eqWatch,
}).catch(e => console.error('Soranix services failed to start', e));

// links shared to Soranix (Share > Soranix, or a spotify: link)
ipcMain.handle('start-link', async () => (await Sx.startLink()).text || '');
Sx.addListener('link', d => pageSend('link-event', { type: 'open', text: d.text }));

// Spotify Premium's login: a page on top; Spotify's answer (sent to http://127.0.0.1:8888/...) reloads the player
let loginWin = null;
function openLogin(url) {
  if (!String(url).startsWith('https://accounts.spotify.com/')) return;
  if (loginWin && !loginWin.isDestroyed()) { loginWin.loadURL(url); loginWin.show(); return; }
  loginWin = new BrowserWindow({ title: 'Log in to Spotify', webPreferences: { partition: '' } });
  loginWin.webContents.setUserAgent(DESKTOP_UA);
  const finish = (ev, to) => {
    if (!String(to).startsWith('http://127.0.0.1:8888')) return;
    ev.preventDefault();
    loginWin.destroy(); loginWin = null;
    location.href = to;
  };
  loginWin.webContents.on('will-navigate', finish);
  loginWin.on('closed', () => { loginWin = null; });
  loginWin.loadURL(url);
  loginWin.show();
}

// the local player: tell the native side which file each song id is (it serves /lf/<id>)
const lfTell = r => {
  const map = {};
  for (const t of r?.tracks || []) if (t?.id && t.path) map[t.id] = t.path;
  if (Object.keys(map).length) try { fsCall('lfMap', { map }); } catch {}
  return r;
};
onPage('lf-event', (_e, m) => lfTell(m));

const call = ch => async (...a) => { await ready; return invoke(ch, ...a); };
const on = ch => cb => onPage(ch, (_e, m) => cb(m));

window.desktop = {
  minimize: () => Sx.background(),
  quit: () => Sx.background(),
  close: () => Sx.background(),
  platform: 'android',
  onLayerShown: cb => Sx.addListener('shown', d => cb(!!d.v)),   // (rests its drawing while Soranix is in the background)
  onFullscreenExit: () => {},
  openLogin,
  setBalance: () => {},
  setDuck: () => {},
  ytm: (fn, args) => call('ytm')(fn, args || []),
  onYtm: on('ytm-event'),
  sc: (fn, args) => call('sc')(fn, args || []),
  scapi: (fn, args) => call('scapi')(fn, args || []),
  ndapi: (fn, args) => call('ndapi')(fn, args || []),
  pxapi: (fn, args) => call('pxapi')(fn, args || []),
  lastfm: (fn, args) => call('lastfm')(fn, args || {}),
  spotifyEmbed: id => call('spotify-embed')(id),
  spw: (fn, args) => call('spw')(fn, args || []),
  onSpw: on('spw-event'),
  setEq: s => call('eq')(s),
  audioStats: () => call('audio-stats')(),
  limusicLyrics: id => call('limusic-lyrics')(id),
  ytComments: id => call('yt-comments')(id),
  ytCommentsMore: (ctx, token) => call('yt-comments-more')(ctx, token),
  ytLikeComment: (action, ctx) => call('yt-like-comment')(action, ctx),
  ytDeleteComment: (action, ctx) => call('yt-like-comment')(action, ctx),
  ytPostComment: (id, body, ts, ctx) => call('yt-post-comment')(id, body, ts, ctx),
  ytSubscribe: (channelId, on_, ctx) => call('yt-subscribe')(channelId, !!on_, ctx),
  netease: (fn, arg) => call('netease-lyrics')(fn, arg),
  onThumbCmd: () => {},   // (the lock screen and headset buttons come through navigator.mediaSession: media.js)
  skins: (fn, name, bytes) => call('skins')(fn, name, bytes),
  presets: (fn, name, text) => call('presets')(fn, name, text),
  resolveLink: url => call('resolve-link')(url),
  lrclibPublish: d => call('lrclib-publish')(d),
  startLink: () => call('start-link')(),
  onLink: on('link-event'),
  lf: async (fn, arg) => lfTell(await call('lf')(fn, arg)),
  onLf: on('lf-event'),
  filePath: f => f?.path || '',
  appVersion: async () => globalThis.__SORANIX_VERSION,
  onUpdate: () => {},
  updateManaged: async () => true,
  updateProgress: async () => null,
};
document.documentElement.classList.add('android');
setupMedia();
setupMobile();
window.__sxSend = send;
