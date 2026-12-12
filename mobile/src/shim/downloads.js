// Downloads need yt-dlp and ffmpeg, programs Android can't run.
module.exports = function setupDownloads({ ipcMain }) {
  ipcMain.handle('dl', async () => { throw new Error('not available on Android'); });
};
