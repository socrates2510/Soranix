export const cpus = () => Array.from({ length: Math.max(2, navigator.hardwareConcurrency || 4) }, () => ({}));
export const platform = () => 'android';
export const homedir = () => '/sdcard';
export const tmpdir = () => '/tmp';
export const EOL = '\n';
export default { cpus, platform, homedir, tmpdir, EOL };
