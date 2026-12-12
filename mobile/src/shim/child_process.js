// No programs to start on Android: every attempt fails, as if the program weren't there.
const fail = (...a) => { const cb = a.find(x => typeof x === 'function'); if (cb) setTimeout(() => cb(new Error('not available on Android'), '', ''), 0); return { on() { return this; }, kill() {}, stdout: { on() {} }, stderr: { on() {} }, stdin: { write() {}, end() {} } }; };
export const spawn = fail, execFile = fail, exec = fail, fork = fail;
export default { spawn, execFile, exec, fork };
