// navigator.mediaSession for Android: WebViews have one, but it reaches nothing. Soranix's page
// already fills it in (song, artist, cover, playing or paused, position) and answers its buttons,
// so here it's replaced by one that tells the native media service (lock screen, notification,
// headset and Bluetooth buttons, playing on with the screen off).
import { Sx } from './native.js';

export function setupMedia() {
  const handlers = {};
  let meta = null, state = 'none', pos = { duration: 0, position: 0 }, posAt = 0, timer = 0;
  const art = m => {
    const a = (m?.artwork || []).filter(x => x?.src);
    const big = a.sort((x, y) => (parseInt(y.sizes) || 0) - (parseInt(x.sizes) || 0))[0];
    return big ? new URL(big.src, location.href).href : '';
  };
  const push = () => {
    clearTimeout(timer);
    timer = setTimeout(() => {
      const playing = state === 'playing';
      const position = pos.position + (playing && posAt ? (Date.now() - posAt) / 1000 : 0);
      Sx.media({
        active: !!meta && state !== 'none', playing,
        title: meta?.title || '', artist: meta?.artist || '', album: meta?.album || '', art: art(meta),
        duration: pos.duration || 0, position: Math.max(0, Math.min(pos.duration || 1e9, position)),
      }).catch(() => {});
    }, 50);
  };
  class MediaMetadata {
    constructor(o = {}) { this.title = o.title || ''; this.artist = o.artist || ''; this.album = o.album || ''; this.artwork = o.artwork || []; }
  }
  window.MediaMetadata = MediaMetadata;
  const ms = {
    get metadata() { return meta; },
    set metadata(m) { meta = m; push(); },
    get playbackState() { return state; },
    set playbackState(s) { state = s; push(); },
    setActionHandler(a, f) { handlers[a] = f; },
    setPositionState(p = {}) { pos = { duration: +p.duration || 0, position: +p.position || 0 }; posAt = Date.now(); push(); },
    setMicrophoneActive() {}, setCameraActive() {},
  };
  Object.defineProperty(Navigator.prototype, 'mediaSession', { get: () => ms, configurable: true });
  // The page plays a silent looping sound while music plays, so Windows shows its media controls.
  // Here it would take the sound over from YouTube Music's page (Android gives the sound to one
  // player at a time), so it doesn't play: the controls come from the native media service.
  // HLS streams (SoundCloud) go through hls.js, as on the desktop: Android's own HLS player fails on them
  const can0 = HTMLMediaElement.prototype.canPlayType;
  HTMLMediaElement.prototype.canPlayType = function (t) { return /mpegurl/i.test(String(t)) ? '' : can0.call(this, t); };
  const play0 = HTMLMediaElement.prototype.play;
  HTMLMediaElement.prototype.play = function () {
    if (this.loop && this.volume <= 0.011 && String(this.src).startsWith('blob:')) return Promise.resolve();
    return play0.apply(this, arguments);
  };
  Sx.addListener('media', d => {
    const f = handlers[d.action];
    if (d.action === 'play' && state === 'playing') return;
    if (f) f({ action: d.action, seekTime: d.seekTime });
    else if (d.action === 'stop' && handlers.pause) handlers.pause({ action: 'pause' });
  });
}
