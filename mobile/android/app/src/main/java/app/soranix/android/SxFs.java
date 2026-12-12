package app.soranix.android;

import android.content.Context;
import android.content.res.AssetManager;
import android.media.MediaMetadataRetriever;
import android.os.Environment;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceResponse;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The desktop app's main process reads and writes files synchronously (Node's fs). The Android
 * build runs that same code in the page, so this gives it a small synchronous file system:
 * one call, `SxFsNative.call(token, op, json)`, answering JSON. Only Soranix's own page knows the
 * token (it is put into frames of http://127.0.0.1:8888 only), so other frames can't use it.
 *
 * Paths under /app are the app's bundled files (read only); everything else is a real path:
 * the settings folder (userData) or music folders you picked.
 */
public class SxFs {
    static final String APP = "/app";
    private final Context ctx;
    private final AssetManager assets;
    final String token;
    final File userData;
    /** Local player: song id -> file, for http://127.0.0.1:8888/lf/<id> */
    final Map<String, String> lf = new ConcurrentHashMap<>();

    SxFs(Context ctx, String token) {
        this.ctx = ctx;
        this.assets = ctx.getAssets();
        this.token = token;
        this.userData = new File(ctx.getFilesDir(), "userData");
        userData.mkdirs();
    }

    @JavascriptInterface
    public String call(String tok, String op, String json) {
        JSONObject out = new JSONObject();
        try {
            if (!token.equals(tok)) throw new SecurityException("not allowed");
            JSONObject a = json == null || json.isEmpty() ? new JSONObject() : new JSONObject(json);
            out.put("v", run(op, a));
        } catch (FsError e) {
            try { out.put("e", e.getMessage()); out.put("code", e.code); } catch (Exception ignored) {}
        } catch (Throwable e) {
            try { out.put("e", String.valueOf(e.getMessage())); out.put("code", "EIO"); } catch (Exception ignored) {}
        }
        return out.toString();
    }

    static class FsError extends Exception {
        final String code;
        FsError(String code, String msg) { super(code + ": " + msg); this.code = code; }
    }

    private String asset(String p) { String r = p.substring(APP.length()); while (r.startsWith("/")) r = r.substring(1); return "public" + (r.isEmpty() ? "" : "/" + r); }
    private boolean isApp(String p) { return p.equals(APP) || p.startsWith(APP + "/"); }

    private Object run(String op, JSONObject a) throws Exception {
        String p = a.optString("p", "");
        switch (op) {
            case "info": {
                JSONObject o = new JSONObject();
                o.put("userData", userData.getAbsolutePath());
                o.put("music", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC).getAbsolutePath());
                o.put("downloads", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).getAbsolutePath());
                o.put("home", Environment.getExternalStorageDirectory().getAbsolutePath());
                o.put("temp", ctx.getCacheDir().getAbsolutePath());
                o.put("sdk", android.os.Build.VERSION.SDK_INT);
                o.put("allFiles", SxPlugin.hasAllFiles());
                return o;
            }
            case "readFile": {
                byte[] b = readAll(p);
                return "base64".equals(a.optString("enc")) ? Base64.encodeToString(b, Base64.NO_WRAP) : new String(b, StandardCharsets.UTF_8);
            }
            case "read": {
                long pos = a.optLong("pos", 0); int len = a.optInt("len", 0);
                if (isApp(p)) {
                    byte[] all = readAll(p);
                    int s = (int) Math.min(all.length, pos), e = (int) Math.min(all.length, pos + len);
                    byte[] r = new byte[e - s]; System.arraycopy(all, s, r, 0, e - s);
                    return Base64.encodeToString(r, Base64.NO_WRAP);
                }
                File f = file(p);
                try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
                    r.seek(pos);
                    byte[] buf = new byte[len]; int n = 0;
                    while (n < len) { int k = r.read(buf, n, len - n); if (k < 0) break; n += k; }
                    byte[] out = new byte[n]; System.arraycopy(buf, 0, out, 0, n);
                    return Base64.encodeToString(out, Base64.NO_WRAP);
                }
            }
            case "writeFile": {
                if (isApp(p)) throw new FsError("EROFS", p);
                File f = new File(p);
                File dir = f.getParentFile(); if (dir != null && !dir.exists()) throw new FsError("ENOENT", p);
                String data = a.optString("data", "");
                byte[] b = "base64".equals(a.optString("enc")) ? Base64.decode(data, Base64.DEFAULT) : data.getBytes(StandardCharsets.UTF_8);
                try (FileOutputStream o = new FileOutputStream(f, a.optBoolean("append"))) { o.write(b); }
                return true;
            }
            case "exists": {
                if (isApp(p)) { try { if (assets.list(asset(p)).length > 0) return true; } catch (IOException ignored) {} try (InputStream ignored = assets.open(asset(p))) { return true; } catch (IOException e) { return false; } }
                return new File(p).exists();
            }
            case "stat": {
                JSONObject o = new JSONObject();
                if (isApp(p)) {
                    String[] l = null; try { l = assets.list(asset(p)); } catch (IOException ignored) {}
                    if (l != null && l.length > 0) { o.put("dir", true); o.put("size", 0); o.put("mtimeMs", 0); return o; }
                    byte[] b = readAll(p); o.put("file", true); o.put("size", b.length); o.put("mtimeMs", 0); return o;
                }
                File f = new File(p);
                if (!f.exists()) throw new FsError("ENOENT", "no such file or directory, stat '" + p + "'");
                o.put("file", f.isFile()); o.put("dir", f.isDirectory()); o.put("size", f.length()); o.put("mtimeMs", f.lastModified());
                return o;
            }
            case "readdir": {
                JSONArray arr = new JSONArray();
                if (isApp(p)) {
                    String[] l = assets.list(asset(p));
                    if (l == null) throw new FsError("ENOENT", p);
                    for (String n : l) {
                        boolean dir = false; try { String[] s = assets.list(asset(p) + "/" + n); dir = s != null && s.length > 0; } catch (IOException ignored) {}
                        JSONObject e = new JSONObject(); e.put("n", n); e.put("d", dir); arr.put(e);
                    }
                    return arr;
                }
                File f = new File(p);
                File[] l = f.listFiles();
                if (l == null) throw new FsError(f.exists() ? "EACCES" : "ENOENT", "can't read the folder '" + p + "'");
                for (File c : l) { JSONObject e = new JSONObject(); e.put("n", c.getName()); e.put("d", c.isDirectory()); arr.put(e); }
                return arr;
            }
            case "mkdir": {
                if (isApp(p)) return true;
                File f = new File(p);
                if (!f.exists() && !(a.optBoolean("recursive") ? f.mkdirs() : f.mkdir())) throw new FsError("ENOENT", p);
                return true;
            }
            case "rm": {
                if (isApp(p)) throw new FsError("EROFS", p);
                File f = new File(p);
                if (!f.exists()) { if (a.optBoolean("force")) return true; throw new FsError("ENOENT", p); }
                del(f, a.optBoolean("recursive"));
                return true;
            }
            case "rename": {
                File from = new File(a.getString("a")), to = new File(a.getString("b"));
                if (to.exists()) to.delete();
                if (!from.renameTo(to)) throw new FsError("EIO", "rename " + from);
                return true;
            }
            case "copy": {
                String from = a.getString("a");
                byte[] b = readAll(from);
                try (FileOutputStream o = new FileOutputStream(a.getString("b"))) { o.write(b); }
                return true;
            }
            case "lfMap": {
                JSONObject m = a.getJSONObject("map");
                for (Iterator<String> it = m.keys(); it.hasNext(); ) { String k = it.next(); lf.put(k, m.getString(k)); }
                return true;
            }
            case "tags": return tags(p, a.optBoolean("cover"));
        }
        throw new FsError("ENOSYS", op);
    }

    private static void del(File f, boolean rec) {
        if (rec && f.isDirectory()) { File[] l = f.listFiles(); if (l != null) for (File c : l) del(c, true); }
        f.delete();
    }

    private File file(String p) throws FsError {
        File f = new File(p);
        if (!f.exists()) throw new FsError("ENOENT", "no such file or directory, open '" + p + "'");
        if (f.isDirectory()) throw new FsError("EISDIR", p);
        return f;
    }

    byte[] readAll(String p) throws Exception {
        InputStream in;
        if (isApp(p)) {
            try { in = assets.open(asset(p)); } catch (IOException e) { throw new FsError("ENOENT", "no such file or directory, open '" + p + "'"); }
        } else in = new FileInputStream(file(p));
        try (InputStream i = in) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[65536]; int n;
            while ((n = i.read(buf)) > 0) o.write(buf, 0, n);
            return o.toByteArray();
        }
    }

    /** What Android itself reads from a music file (backup for formats the page's tag reader skips). */
    private JSONObject tags(String p, boolean cover) throws Exception {
        JSONObject o = new JSONObject();
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(p);
            o.put("title", nz(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)));
            o.put("artist", nz(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)));
            o.put("album", nz(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)));
            o.put("dur", parse(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)));
            o.put("kbps", parse(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)) / 1000);
            if (cover) { byte[] pic = r.getEmbeddedPicture(); if (pic != null) o.put("cover", Base64.encodeToString(pic, Base64.NO_WRAP)); }
        } finally { try { r.release(); } catch (Exception ignored) {} }
        return o;
    }
    private static String nz(String s) { return s == null ? "" : s; }
    private static long parse(String s) { try { return Long.parseLong(s); } catch (Exception e) { return 0; } }

    // ------------------------------------------------------------ the local player's files
    static final Map<String, String> MIME = new HashMap<>();
    static {
        MIME.put("mp3", "audio/mpeg"); MIME.put("m4a", "audio/mp4"); MIME.put("mp4", "audio/mp4"); MIME.put("aac", "audio/aac");
        MIME.put("flac", "audio/flac"); MIME.put("ogg", "audio/ogg"); MIME.put("oga", "audio/ogg"); MIME.put("opus", "audio/ogg");
        MIME.put("wav", "audio/wav"); MIME.put("webm", "audio/webm"); MIME.put("weba", "audio/webm");
        MIME.put("jpg", "image/jpeg"); MIME.put("jpeg", "image/jpeg"); MIME.put("png", "image/png");
    }
    static String mime(String name) {
        int i = name.lastIndexOf('.');
        String m = i < 0 ? null : MIME.get(name.substring(i + 1).toLowerCase(Locale.ROOT));
        return m == null ? "application/octet-stream" : m;
    }

    private String lfPath(String id) {
        String p = lf.get(id);
        if (p != null) return p;
        // (not told yet: the saved list knows every song's id)
        try {
            JSONObject cache = new JSONObject(new String(readAll(new File(userData, "local-music.json").getAbsolutePath()), StandardCharsets.UTF_8)).optJSONObject("cache");
            if (cache != null) for (Iterator<String> it = cache.keys(); it.hasNext(); ) {
                String k = it.next(); JSONObject c = cache.optJSONObject(k);
                if (c != null) lf.put(String.valueOf(c.opt("id")), k);
            }
        } catch (Exception ignored) {}
        return lf.get(id);
    }

    /** http://127.0.0.1:8888/lf/<id> (the song, with byte ranges) and /lf-art/<id> (its cover) */
    WebResourceResponse serve(String path, Map<String, String> reqHeaders) {
        boolean art = path.startsWith("/lf-art/");
        String id = path.substring(art ? 8 : 4);
        String p = lfPath(id);
        Map<String, String> h = new HashMap<>();
        h.put("Access-Control-Allow-Origin", "*");
        h.put("Cache-Control", art ? "max-age=3600" : "no-store");
        if (p == null || !new File(p).isFile()) return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", h, new ByteArrayInputStream(new byte[0]));
        try {
            if (art) {
                byte[] pic = null;
                MediaMetadataRetriever r = new MediaMetadataRetriever();
                try { r.setDataSource(p); pic = r.getEmbeddedPicture(); } catch (Exception ignored) {} finally { try { r.release(); } catch (Exception ignored) {} }
                if (pic != null) return new WebResourceResponse("image/jpeg", null, 200, "OK", h, new ByteArrayInputStream(pic));
                File dir = new File(p).getParentFile();
                for (String n : new String[] { "cover.jpg", "folder.jpg", "front.jpg", "cover.png", "folder.png", "front.png", "Cover.jpg", "Folder.jpg", "AlbumArt.jpg" }) {
                    File c = new File(dir, n);
                    if (c.isFile()) return new WebResourceResponse(mime(n), null, 200, "OK", h, new FileInputStream(c));
                }
                return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", h, new ByteArrayInputStream(new byte[0]));
            }
            File f = new File(p);
            long total = f.length();
            String mime = mime(f.getName());
            h.put("Accept-Ranges", "bytes");
            String range = null;
            for (Map.Entry<String, String> e : reqHeaders.entrySet()) if (e.getKey().equalsIgnoreCase("range")) range = e.getValue();
            long start = 0, end = total - 1;
            int status = 200;
            if (range != null && range.startsWith("bytes=")) {
                String[] se = range.substring(6).split("-", -1);
                try { if (!se[0].isEmpty()) start = Long.parseLong(se[0]); if (se.length > 1 && !se[1].isEmpty()) end = Math.min(total - 1, Long.parseLong(se[1])); } catch (Exception ignored) {}
                if (start >= total) { h.put("Content-Range", "bytes */" + total); return new WebResourceResponse(mime, null, 416, "Range Not Satisfiable", h, new ByteArrayInputStream(new byte[0])); }
                status = 206;
                h.put("Content-Range", "bytes " + start + "-" + end + "/" + total);
            }
            h.put("Content-Length", String.valueOf(end - start + 1));
            FileInputStream in = new FileInputStream(f);
            long skip = start; while (skip > 0) { long k = in.skip(skip); if (k <= 0) break; skip -= k; }
            final long left0 = end - start + 1;
            InputStream body = new FilterInputStream(in) {
                long left = left0;
                @Override public int read() throws IOException { if (left <= 0) return -1; int c = super.read(); if (c >= 0) left--; return c; }
                @Override public int read(byte[] b, int off, int len) throws IOException {
                    if (left <= 0) return -1;
                    int n = super.read(b, off, (int) Math.min(len, left)); if (n > 0) left -= n; return n;
                }
            };
            return new WebResourceResponse(mime, null, status, status == 206 ? "Partial Content" : "OK", h, body);
        } catch (Exception e) {
            return new WebResourceResponse("text/plain", "utf-8", 500, "Error", h, new ByteArrayInputStream(new byte[0]));
        }
    }
}
