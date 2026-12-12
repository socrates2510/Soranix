// Globals the desktop (Node) code expects, for everything bundled into the Android bridge.
import { Buffer as B } from 'buffer';
import { nfetch } from './fetch.js';
export const Buffer = B;
export const fetch = nfetch;
const chrome = (/Chrome\/([\d.]+)/.exec(navigator.userAgent) || [])[1] || '140.0.0.0';
export const process = { platform: 'android', env: {}, versions: { chrome, node: '22.0.0', electron: '0' }, argv: [], execPath: '/system/bin/soranix', cwd: () => '/app', on() {}, nextTick: (f, ...a) => queueMicrotask(() => f(...a)) };
