# Soranix for Android

The same Soranix, on an Android phone: the desktop player's own page (skins, windows, playlist,
library, lyrics, visuals) in an Android app, stacked in one column as wide as the screen.

It's a personal build to install yourself (a debug-signed APK), not a Play Store app: Soranix
removes YouTube's ads and reads Spotify through its web player, which the store doesn't allow.

## What works

| Service | On Android |
|---|---|
| YouTube Music | Search, Discover, your library once signed in, playing in the background with the screen off, ads removed |
| SoundCloud | Search, Discover, sign-in, playing (HLS through hls.js, as on the desktop) |
| Navidrome / Subsonic | Everything the desktop has (http servers on your network too) |
| Plex | Same code as the desktop (sign-in opens plex.tv in your browser) |
| Local player | Music folders on the phone or an SD card, with tags, covers and `.lrc` lyrics |
| Spotify Free | Signs in on Spotify's own page; songs play through YouTube Music |
| Spotify Premium | Needs your own Client ID with the Redirect URI `http://127.0.0.1:8888/` (same as the desktop). Widevine is available in the app's WebView, but Spotify's player is only lightly tested on Android |

Also: the lock screen / notification / headset and Bluetooth buttons (play, pause, next, previous,
seek), Last.fm, lyrics (LRCLIB, NetEase, Limusic), song comments, skins and MilkDrop presets,
links shared to Soranix from other apps.

Not on Android: downloads (they need yt-dlp and ffmpeg), Discord activity, the tray, global
hotkeys, always on top, sound output choice, watching copied links, updates from GitHub (install a
newer APK over the old one instead).

## Build

Needs Node, JDK 21 and the Android SDK (Homebrew: `openjdk@21`, `android-commandlinetools`).

```sh
cd mobile
npm install
sh apk.sh            # -> mobile/Soranix.apk
sh apk.sh install    # ... and installs it on the phone connected with adb
```

Copy `Soranix.apk` to the phone and open it (allow installing from that app when Android asks).
To update, install the new APK over the old one: your settings and sign-ins stay. APKs have to be
signed with the same key to update each other, so build them on the same computer.

## How it works

The desktop app is Electron: the page (`index.html`, `app.js`, ...) talks to `main.js` through
`window.desktop` (`preload.js`). On Android:

- **`build.mjs`** copies the page's files into `www/`, and takes `main.js`'s service sections
  (YouTube Music, Spotify web session, SoundCloud, local player, skins, links, LRCLIB, Navidrome,
  Plex, Last.fm) **as they are** into `gen/main-sections.js`, so upstream changes come along with
  each build. It fails loudly if one of the section markers it looks for disappears.
- That code runs in the page, bundled with small stand-ins for what it expects from Node and
  Electron (`src/shim/`): `fs` is a synchronous file system over the native side, `fetch` is
  native (no CORS, any headers, Set-Cookie readable), `BrowserWindow` is a WebView,
  `session.cookies` is Android's cookie store, `dialog` is Android's file / folder picker.
- **`src/desktop.js`** builds `window.desktop` like `preload.js` does, from those handlers.
- **`src/media.js`** gives the page a working `navigator.mediaSession` (WebViews have one that
  reaches nothing), which drives the native media service.
- **`src/mobile.js`** + **`src/android.css`**: the phone layout and the Back button.
- **Native side** (`android/app/src/main/java/app/soranix/android/`):
  - `MainActivity`: the page at `http://127.0.0.1:8888` (the desktop's address, so Spotify's
    Redirect URI is the same), local songs at `/lf/<id>` with byte ranges, Deezer's lists asked natively.
  - `SxWeb`: the hidden windows (YouTube Music, Spotify, SoundCloud) as WebViews behind the
    player, shown on top under a Done bar to sign in. They present themselves as desktop Chrome
    throughout (user agent, client hints, platform, no touch), or YouTube stops streaming after a
    minute and Google's sign-in refuses them.
  - `SxPlugin`: network, cookies, pickers, links. `SxFs`: the synchronous file system.
  - `SxMediaService`: the foreground service that keeps playing with the screen off, and the
    media session / notification.
  - `SxMainWebView`: the page never counts as hidden, so it keeps moving on to the next song in
    the background (it's told separately when it isn't on screen, to rest its drawing).
