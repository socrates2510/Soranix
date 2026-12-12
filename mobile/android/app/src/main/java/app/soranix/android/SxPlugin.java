package app.soranix.android;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.Settings;
import android.database.Cursor;
import android.util.Base64;
import android.webkit.CookieManager;
import android.webkit.WebStorage;
import android.widget.Toast;

import androidx.activity.result.ActivityResult;
import androidx.core.content.ContextCompat;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** What the desktop app's main process did with Electron and Node, done natively for the page. */
@CapacitorPlugin(name = "Sx")
public class SxPlugin extends Plugin {
    static SxPlugin instance;
    private final ExecutorService net = Executors.newFixedThreadPool(6);
    @Override public void load() { instance = this; }

    // the app on screen or not (the pages themselves always think they're seen, so they keep playing)
    @Override protected void handleOnResume() { JSObject d = new JSObject(); d.put("v", true); notifyListeners("shown", d); }
    @Override protected void handleOnStop() { JSObject d = new JSObject(); d.put("v", false); notifyListeners("shown", d); }
    private SxWeb web() { return ((MainActivity) getActivity()).web; }

    void emit(String ev, JSObject d) { notifyListeners(ev, d); }

    static void openExternal(Activity act, String url) {
        try {
            Intent i = url.startsWith("intent:") ? Intent.parseUri(url, Intent.URI_INTENT_SCHEME) : new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(i);
        } catch (Exception e) {
            act.runOnUiThread(() -> Toast.makeText(act, "No app can open this link", Toast.LENGTH_SHORT).show());
        }
    }

    static boolean hasAllFiles() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return instance != null && ContextCompat.checkSelfPermission(instance.getContext(), android.Manifest.permission.READ_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    // ------------------------------------------------------------ network (no CORS, any headers)
    @PluginMethod public void http(PluginCall call) {
        net.execute(() -> {
            try {
                String url = call.getString("url");
                String method = call.getString("method", "GET");
                JSObject headers = call.getObject("headers", new JSObject());
                String body = call.getString("body", null);
                boolean b64 = "base64".equals(call.getString("bodyEnc", ""));
                boolean follow = !"manual".equals(call.getString("redirect", "follow"));
                int timeout = call.getInt("timeout", 30000);
                HttpURLConnection c = null;
                for (int hop = 0; hop < 10; hop++) {
                    c = (HttpURLConnection) new URL(url).openConnection();
                    c.setInstanceFollowRedirects(false);
                    c.setConnectTimeout(Math.min(timeout, 20000));
                    c.setReadTimeout(timeout);
                    c.setUseCaches(false);
                    c.setRequestMethod(method);
                    for (Iterator<String> it = headers.keys(); it.hasNext(); ) { String k = it.next(); c.setRequestProperty(k, headers.getString(k)); }
                    if (body != null && !method.equals("GET") && !method.equals("HEAD")) {
                        byte[] bytes = b64 ? Base64.decode(body, Base64.DEFAULT) : body.getBytes(StandardCharsets.UTF_8);
                        c.setDoOutput(true);
                        c.setFixedLengthStreamingMode(bytes.length);
                        try (OutputStream o = c.getOutputStream()) { o.write(bytes); }
                    }
                    int st = c.getResponseCode();
                    if (follow && st >= 300 && st < 400 && c.getHeaderField("Location") != null) {
                        url = new URL(new URL(url), c.getHeaderField("Location")).toString();
                        if (st != 307 && st != 308) { method = "GET"; body = null; }
                        c.disconnect();
                        continue;
                    }
                    break;
                }
                int st = c.getResponseCode();
                JSArray hs = new JSArray();
                for (Map.Entry<String, List<String>> e : c.getHeaderFields().entrySet()) {
                    if (e.getKey() == null) continue;
                    for (String v : e.getValue()) { JSArray p = new JSArray(); p.put(e.getKey()); p.put(v); hs.put(p); }
                }
                InputStream in = st >= 400 ? c.getErrorStream() : c.getInputStream();
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                if (in != null) try (InputStream i = in) { byte[] buf = new byte[65536]; int n; while ((n = i.read(buf)) > 0) o.write(buf, 0, n); }
                JSObject r = new JSObject();
                r.put("status", st);
                r.put("statusText", c.getResponseMessage() == null ? "" : c.getResponseMessage());
                r.put("url", url);
                r.put("headers", hs);
                r.put("body", Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP));
                c.disconnect();
                call.resolve(r);
            } catch (Exception e) {
                call.reject(e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        });
    }

    // ------------------------------------------------------------ cookies (all WebViews share them)
    @PluginMethod public void cookiesGet(PluginCall call) {
        String s = CookieManager.getInstance().getCookie(call.getString("url"));
        JSArray out = new JSArray();
        if (s != null) for (String part : s.split(";\\s*")) {
            int i = part.indexOf('='); if (i < 1) continue;
            JSObject c = new JSObject(); c.put("name", part.substring(0, i).trim()); c.put("value", part.substring(i + 1)); out.put(c);
        }
        JSObject r = new JSObject(); r.put("cookies", out); call.resolve(r);
    }

    @PluginMethod public void cookiesSet(PluginCall call) {
        CookieManager.getInstance().setCookie(call.getString("url"), call.getString("cookie"), ok -> { CookieManager.getInstance().flush(); call.resolve(); });
    }

    @PluginMethod public void cookiesRemove(PluginCall call) {
        String url = call.getString("url"), name = call.getString("name");
        expire(url, name);
        CookieManager.getInstance().flush();
        call.resolve();
    }

    private static void expire(String url, String name) {
        CookieManager cm = CookieManager.getInstance();
        String host = Uri.parse(url).getHost();
        String past = "=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0";
        cm.setCookie(url, name + past + "; Path=/");
        if (host != null) {
            cm.setCookie(url, name + past + "; Path=/; Domain=" + host);
            String[] parts = host.split("\\.");
            for (int i = 0; i < parts.length - 1; i++) {
                StringBuilder d = new StringBuilder();
                for (int j = i; j < parts.length; j++) d.append('.').append(parts[j]);
                cm.setCookie(url, name + past + "; Path=/; Domain=" + d);
            }
        }
    }

    /** Electron's clearStorageData for one site group: its cookies and its pages' storage. */
    @PluginMethod public void storageClear(PluginCall call) {
        try {
            JSONArray urls = call.getArray("urls");
            CookieManager cm = CookieManager.getInstance();
            for (int k = 0; k < urls.length(); k++) {
                String u = urls.getString(k);
                String s = cm.getCookie(u);
                if (s != null) for (String part : s.split(";\\s*")) { int i = part.indexOf('='); if (i > 0) expire(u, part.substring(0, i).trim()); }
                Uri p = Uri.parse(u);
                WebStorage.getInstance().deleteOrigin(p.getScheme() + "://" + p.getHost());
            }
            cm.flush();
            call.resolve();
        } catch (Exception e) { call.reject(e.getMessage()); }
    }

    // ------------------------------------------------------------ hidden pages
    @PluginMethod public void webCreate(PluginCall call) {
        getActivity().runOnUiThread(() -> {
            try { web().create(call.getString("id"), call.getData()); call.resolve(); } catch (Exception e) { call.reject(e.getMessage()); }
        });
    }
    @PluginMethod public void webLoad(PluginCall call) { getActivity().runOnUiThread(() -> { web().load(call.getString("id"), call.getString("url")); call.resolve(); }); }
    @PluginMethod public void webReload(PluginCall call) { getActivity().runOnUiThread(() -> { web().reload(call.getString("id")); call.resolve(); }); }
    @PluginMethod public void webShow(PluginCall call) { getActivity().runOnUiThread(() -> { web().show(call.getString("id"), call.getString("title")); call.resolve(); }); }
    @PluginMethod public void webHide(PluginCall call) { getActivity().runOnUiThread(() -> { web().hide(call.getString("id"), false); call.resolve(); }); }
    @PluginMethod public void webDestroy(PluginCall call) { getActivity().runOnUiThread(() -> { web().destroy(call.getString("id")); call.resolve(); }); }
    @PluginMethod(returnType = PluginMethod.RETURN_PROMISE) public void webExec(PluginCall call) {
        getActivity().runOnUiThread(() -> web().exec(call.getString("id"), call.getString("js"), call.getBoolean("expr", true), call));
    }

    // ------------------------------------------------------------ links, files, permissions
    @PluginMethod public void openExternal(PluginCall call) { openExternal(getActivity(), call.getString("url")); call.resolve(); }

    @PluginMethod public void background(PluginCall call) { getActivity().runOnUiThread(() -> getActivity().moveTaskToBack(true)); call.resolve(); }

    @PluginMethod public void toast(PluginCall call) {
        getActivity().runOnUiThread(() -> Toast.makeText(getContext(), call.getString("text", ""), Toast.LENGTH_SHORT).show());
        call.resolve();
    }

    @PluginMethod public void startLink(PluginCall call) {
        JSObject r = new JSObject(); r.put("text", ((MainActivity) getActivity()).takeLink()); call.resolve(r);
    }

    /** Local player: "All files access", so music folders can be read with their .lrc files and covers. */
    @PluginMethod public void allFiles(PluginCall call) {
        JSObject r = new JSObject();
        if (hasAllFiles() || !call.getBoolean("ask", false)) { r.put("ok", hasAllFiles()); call.resolve(r); return; }
        if (Build.VERSION.SDK_INT >= 30) {
            Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getContext().getPackageName()));
            try { startActivityForResult(call, i, "allFilesDone"); }
            catch (ActivityNotFoundException e) { startActivityForResult(call, new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION), "allFilesDone"); }
        } else {
            getActivity().requestPermissions(new String[] { android.Manifest.permission.READ_EXTERNAL_STORAGE }, 41);
            r.put("ok", false); call.resolve(r);
        }
    }
    @ActivityCallback private void allFilesDone(PluginCall call, ActivityResult res) {
        JSObject r = new JSObject(); r.put("ok", hasAllFiles()); call.resolve(r);
    }

    /** dialog.showOpenDialog: a folder or files, answered as real paths */
    @PluginMethod public void pick(PluginCall call) {
        boolean folder = call.getBoolean("folder", false);
        Intent i;
        if (folder) i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        else {
            i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType(call.getString("type", "audio/*"));
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, call.getBoolean("multiple", true));
        }
        startActivityForResult(call, i, "picked");
    }
    @ActivityCallback private void picked(PluginCall call, ActivityResult res) {
        JSObject r = new JSObject(); JSArray paths = new JSArray(); JSArray uris = new JSArray();
        Intent d = res.getData();
        if (res.getResultCode() == Activity.RESULT_OK && d != null) {
            if (d.getClipData() != null) for (int k = 0; k < d.getClipData().getItemCount(); k++) add(d.getClipData().getItemAt(k).getUri(), paths, uris);
            else if (d.getData() != null) add(d.getData(), paths, uris);
        }
        r.put("paths", paths); r.put("uris", uris); call.resolve(r);
    }
    private void add(Uri u, JSArray paths, JSArray uris) {
        uris.put(u.toString());
        String p = pathOf(getContext(), u);
        if (p != null) paths.put(p);
    }

    /** A picked document or folder as a file path (internal storage and SD cards; media picks too). */
    static String pathOf(Context ctx, Uri u) {
        try {
            String auth = u.getAuthority() == null ? "" : u.getAuthority();
            String id;
            if (DocumentsContract.isTreeUri(u) && !DocumentsContract.isDocumentUri(ctx, u)) id = DocumentsContract.getTreeDocumentId(u);
            else id = DocumentsContract.getDocumentId(u);
            if (auth.equals("com.android.externalstorage.documents")) {
                int i = id.indexOf(':');
                String vol = id.substring(0, i), rest = id.substring(i + 1);
                String base = vol.equalsIgnoreCase("primary") ? Environment.getExternalStorageDirectory().getAbsolutePath() : "/storage/" + vol;
                return rest.isEmpty() ? base : base + "/" + rest;
            }
            if (auth.equals("com.android.providers.downloads.documents") && id.startsWith("raw:")) return id.substring(4);
            if (auth.equals("com.android.providers.media.documents")) {
                String n = id.substring(id.indexOf(':') + 1);
                return data(ctx, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, n);
            }
        } catch (Exception ignored) {}
        return null;
    }
    private static String data(Context ctx, Uri table, String id) {
        try (Cursor c = ctx.getContentResolver().query(table, new String[] { MediaStore.MediaColumns.DATA }, "_id=?", new String[] { id }, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {}
        return null;
    }

    // ------------------------------------------------------------ now playing (lock screen, headset, notification)
    @PluginMethod public void media(PluginCall call) {
        JSObject d = call.getData();
        Context ctx = getContext();
        Intent i = new Intent(ctx, SxMediaService.class);
        i.putExtra("state", d.toString());
        boolean on = d.optBoolean("active", false);
        if (!on && !SxMediaService.running) { call.resolve(); return; }
        try {
            if (on && !SxMediaService.running) ContextCompat.startForegroundService(ctx, i);
            else ctx.startService(i);
        } catch (Exception e) { /* (Android refuses a new foreground service from the background) */ }
        call.resolve();
    }

    void mediaAction(String action, long seekMs) {
        JSObject d = new JSObject(); d.put("action", action); if (seekMs >= 0) d.put("seekTime", seekMs / 1000.0);
        notifyListeners("media", d);
    }
}
