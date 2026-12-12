package app.soranix.android;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;

import androidx.core.app.NotificationCompat;
import androidx.media.app.NotificationCompat.MediaStyle;

import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;

/**
 * Keeps Soranix playing with the screen off or another app open (a foreground service, as every
 * music player has), and gives it the lock screen / notification / headset controls. The page
 * tells it what plays through navigator.mediaSession (see mobile/src/media.js); the buttons go
 * back to the page's own media session handlers. (Audio focus is the WebViews' own: they pause
 * for a call or another app's music by themselves.)
 */
public class SxMediaService extends Service {
    static volatile boolean running = false;
    private static final String CH = "playback";
    private static final int ID = 7;
    private MediaSessionCompat session;
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;
    private String artUrl = "";
    private Bitmap art;
    private JSONObject state = new JSONObject();
    private boolean foreground = false;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        running = true;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CH) == null) {
            NotificationChannel c = new NotificationChannel(CH, "Playing now", NotificationManager.IMPORTANCE_LOW);
            c.setShowBadge(false);
            nm.createNotificationChannel(c);
        }
        session = new MediaSessionCompat(this, "Soranix");
        session.setCallback(new MediaSessionCompat.Callback() {
            @Override public void onPlay() { act("play", -1); }
            @Override public void onPause() { act("pause", -1); }
            @Override public void onSkipToNext() { act("nexttrack", -1); }
            @Override public void onSkipToPrevious() { act("previoustrack", -1); }
            @Override public void onStop() { act("stop", -1); }
            @Override public void onSeekTo(long pos) { act("seekto", pos); }
        });
        session.setActive(true);
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "soranix:playback");
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        wifi = wm.createWifiLock(Build.VERSION.SDK_INT >= 29 ? WifiManager.WIFI_MODE_FULL_HIGH_PERF : WifiManager.WIFI_MODE_FULL, "soranix:stream");
    }

    private void act(String a, long pos) { if (SxPlugin.instance != null) SxPlugin.instance.mediaAction(a, pos); }

    @SuppressLint("WakelockTimeout")
    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        try { if (intent != null && intent.hasExtra("state")) state = new JSONObject(intent.getStringExtra("state")); } catch (Exception ignored) {}
        if (intent != null && Intent.ACTION_MEDIA_BUTTON.equals(intent.getAction())) androidx.media.session.MediaButtonReceiver.handleIntent(session, intent);
        boolean active = state.optBoolean("active", false);
        boolean playing = state.optBoolean("playing", false);
        Notification n = build(playing);
        if (!active && foreground) {
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf();
        } else if (!foreground) {
            // once, while Soranix is on screen (or a media button woke it): Android doesn't let an
            // app in the background start this again, so it stays on while a song is loaded, paused too
            try {
                if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                else startForeground(ID, n);
                foreground = true;
            } catch (Exception e) { stopSelf(); }
            // (started by a media button with nothing loaded: Android still wants it in the foreground first)
            if (!active) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); foreground = false; }
        } else {
            getSystemService(NotificationManager.class).notify(ID, n);
        }
        if (playing && active) {
            if (!wake.isHeld()) wake.acquire();
            if (!wifi.isHeld()) wifi.acquire();
        } else {
            if (wake.isHeld()) wake.release();
            if (wifi.isHeld()) wifi.release();
        }
        return START_NOT_STICKY;
    }

    private Notification build(boolean playing) {
        String title = state.optString("title", "Soranix"), artist = state.optString("artist", ""), album = state.optString("album", "");
        long dur = (long) (state.optDouble("duration", 0) * 1000), pos = (long) (state.optDouble("position", 0) * 1000);
        String a = state.optString("art", "");
        if (!a.equals(artUrl)) { artUrl = a; art = null; if (!a.isEmpty()) loadArt(a); }
        MediaMetadataCompat.Builder md = new MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, artist)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, album)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, dur);
        if (art != null) md.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, art);
        session.setMetadata(md.build());
        session.setPlaybackState(new PlaybackStateCompat.Builder()
            .setActions(PlaybackStateCompat.ACTION_PLAY | PlaybackStateCompat.ACTION_PAUSE | PlaybackStateCompat.ACTION_PLAY_PAUSE
                | PlaybackStateCompat.ACTION_SKIP_TO_NEXT | PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS | PlaybackStateCompat.ACTION_STOP | PlaybackStateCompat.ACTION_SEEK_TO)
            .setState(playing ? PlaybackStateCompat.STATE_PLAYING : PlaybackStateCompat.STATE_PAUSED, pos, playing ? 1f : 0f)
            .build());

        Intent open = new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent content = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_stat_soranix)
            .setContentTitle(title)
            .setContentText(artist + (album.isEmpty() ? "" : " · " + album))
            .setContentIntent(content)
            .setLargeIcon(art)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(playing)
            .addAction(android.R.drawable.ic_media_previous, "Previous", button(PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS))
            .addAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play, playing ? "Pause" : "Play",
                button(playing ? PlaybackStateCompat.ACTION_PAUSE : PlaybackStateCompat.ACTION_PLAY))
            .addAction(android.R.drawable.ic_media_next, "Next", button(PlaybackStateCompat.ACTION_SKIP_TO_NEXT))
            .setStyle(new MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1, 2));
        return b.build();
    }

    private PendingIntent button(long action) {
        return androidx.media.session.MediaButtonReceiver.buildMediaButtonPendingIntent(this, action);
    }

    private void loadArt(String url) {
        new Thread(() -> {
            try {
                Bitmap b;
                if (url.startsWith("http://127.0.0.1:8888/lf-art/") && MainActivity.fs != null) {
                    android.webkit.WebResourceResponse r = MainActivity.fs.serve(url.substring("http://127.0.0.1:8888".length()), new HashMap<>());
                    b = r.getStatusCode() == 200 ? BitmapFactory.decodeStream(r.getData()) : null;
                } else {
                    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                    c.setConnectTimeout(8000); c.setReadTimeout(8000);
                    try (InputStream in = c.getInputStream()) { b = BitmapFactory.decodeStream(in); }
                }
                if (b == null || !url.equals(artUrl)) return;
                art = b;
                NotificationManager nm = getSystemService(NotificationManager.class);
                nm.notify(ID, build(state.optBoolean("playing", false)));
            } catch (Exception ignored) {}
        }).start();
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        // swiped away from recent apps while paused: let go; while playing, keep playing
        if (!state.optBoolean("playing", false)) stopSelf();
    }

    @Override public void onDestroy() {
        running = false;
        try { if (wake.isHeld()) wake.release(); if (wifi.isHeld()) wifi.release(); } catch (Exception ignored) {}
        session.release();
        super.onDestroy();
    }
}
