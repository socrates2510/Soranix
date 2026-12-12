// The native side (android/app/src/main/java/app/soranix/android): the Sx plugin (async) and
// the synchronous file system (SxFsNative), which only Soranix's own page can use (__sxTok).
import { registerPlugin } from '@capacitor/core';

export const Sx = registerPlugin('Sx');

export function fsCall(op, args) {
  const raw = window.SxFsNative.call(window.__sxTok || '', op, JSON.stringify(args || {}));
  const r = JSON.parse(raw);
  if (r.e !== undefined) { const e = new Error(r.e); e.code = r.code; throw e; }
  return r.v;
}

let info = null;
export const nativeInfo = () => (info ??= fsCall('info'));
