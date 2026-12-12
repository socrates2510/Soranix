package app.soranix.android;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Message;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.webkit.UserAgentMetadata;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import com.getcapacitor.JSObject;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * The desktop app's hidden windows (music.youtube.com, open.spotify.com, soundcloud.com, the
 * Spotify login) as WebViews. Hidden ones sit full-size behind the player's page (so the sites
 * run as if on screen and keep playing); a shown one (to sign in, or pass a check) goes on top,
 * under a bar with its address and a Done button.
 */
public class SxWeb {
    interface Events { void emit(String event, JSObject data); }

    static class Entry {
        String id;
        WebView view;
        Pattern block, blockHidden, popupHosts;
        String catchPrefix;
        boolean shown;
        String title = "";
        String url = "";
        WebView child;   // a sign-in pop-up (Google, Apple, Facebook) opened by the page
    }

    private final Activity act;
    private final FrameLayout hidden, slot;
    private final View overlay;
    private final TextView bar;
    private final Events events;
    private final Map<String, Entry> views = new HashMap<>();
    private final Map<Integer, com.getcapacitor.PluginCall> calls = new HashMap<>();
    private final AtomicInteger seq = new AtomicInteger();

    SxWeb(Activity act, FrameLayout hidden, View overlay, FrameLayout slot, TextView bar, Button done, Events events) {
        this.act = act; this.hidden = hidden; this.overlay = overlay; this.slot = slot; this.bar = bar; this.events = events;
        done.setOnClickListener(v -> closeRequest());
    }

    Entry get(String id) { return views.get(id); }

    /** The Done button or Back on a shown page: the page decides (most just hide). */
    boolean closeRequest() {
        for (Entry e : views.values()) {
            if (e.child != null) { closeChild(e); return true; }
        }
        for (Entry e : views.values()) if (e.shown) { emit(e, "close-request", null); return true; }
        return false;
    }

    boolean anyShown() { for (Entry e : views.values()) if (e.shown) return true; return false; }

    private void emit(Entry e, String type, JSObject extra) {
        JSObject d = extra == null ? new JSObject() : extra;
        d.put("id", e.id); d.put("type", type);
        if (!d.has("url")) d.put("url", e.url);
        events.emit("web", d);
    }

    @SuppressLint({ "SetJavaScriptEnabled", "JavascriptInterface" })
    void create(String id, JSONObject o) throws Exception {
        destroy(id);
        Entry e = new Entry();
        e.id = id;
        String b = o.optString("block", ""); if (!b.isEmpty()) e.block = Pattern.compile(b);
        String bh = o.optString("blockHidden", ""); if (!bh.isEmpty()) e.blockHidden = Pattern.compile(bh);
        String ph = o.optString("popupHosts", ""); if (!ph.isEmpty()) e.popupHosts = Pattern.compile(ph);
        e.catchPrefix = o.optString("catchPrefix", "");
        WebView w = new WebView(act) {
            // (hidden behind the player, but it plays: never "not on screen" for the page)
            @Override protected void onWindowVisibilityChanged(int v) { super.onWindowVisibilityChanged(View.VISIBLE); }
        };
        e.view = w;
        setup(w, o.optString("ua", ""));
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true);
        w.addJavascriptInterface(new Host(e), "__sxh");
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            StringBuilder s = new StringBuilder();
            // pages that are hidden still think they're seen: no pausing, no "are you still there?"
            // a desktop page all the way through (sites compare the user agent with these)
            if (o.optString("ua", "").contains("Windows NT"))
                s.append("(()=>{try{const N=Navigator.prototype;Object.defineProperty(N,'platform',{get:()=>'Win32',configurable:true});")
                 .append("Object.defineProperty(N,'maxTouchPoints',{get:()=>0,configurable:true});")
                 .append("delete window.ontouchstart;}catch(e){}})();\n");
            s.append("(()=>{try{Object.defineProperty(Document.prototype,'hidden',{get:()=>false,configurable:true});")
             .append("Object.defineProperty(Document.prototype,'visibilityState',{get:()=>'visible',configurable:true});")
             .append("const stop=ev=>ev.stopImmediatePropagation();addEventListener('visibilitychange',stop,true);document.addEventListener('visibilitychange',stop,true);addEventListener('pagehide',stop,true);")
             .append("}catch(e){}if(window.top===window)document.addEventListener('DOMContentLoaded',()=>{try{__sxh.ev('dom-ready',location.href)}catch(e){}});})();\n");
            JSONArray pre = o.optJSONArray("preload");
            if (pre != null) for (int i = 0; i < pre.length(); i++) s.append(pre.getString(i)).append("\n;\n");
            WebViewCompat.addDocumentStartJavaScript(w, s.toString(), Collections.singleton("*"));
        }
        w.setWebViewClient(new WebViewClient() {
            @Override public void onPageStarted(WebView v, String url, Bitmap fav) { e.url = url; emit(e, "did-start-loading", null); emit(e, "did-navigate", null); title(e); }
            @Override public void onPageFinished(WebView v, String url) { e.url = url; emit(e, "did-finish-load", null); }
            @Override public void doUpdateVisitedHistory(WebView v, String url, boolean reload) { e.url = url; emit(e, "did-navigate-in-page", null); title(e); }
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String u = r.getUrl().toString();
                if (!e.catchPrefix.isEmpty() && u.startsWith(e.catchPrefix)) {
                    JSObject d = new JSObject(); d.put("url", u); emit(e, "will-navigate", d);
                    return true;
                }
                String s = r.getUrl().getScheme();
                if (s != null && !s.equals("http") && !s.equals("https") && !s.equals("about") && !s.equals("data") && !s.equals("blob")) {
                    SxPlugin.openExternal(act, u); return true;   // intent:, spotify:, market: ...
                }
                return false;
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                String u = r.getUrl().toString();
                boolean cut = (e.block != null && e.block.matcher(u).find()) || (!e.shown && e.blockHidden != null && e.blockHidden.matcher(u).find());
                if (cut) return new WebResourceResponse("text/plain", "utf-8", 204, "No Content", new HashMap<>(), new ByteArrayInputStream(new byte[0]));
                return null;
            }
            @Override public boolean onRenderProcessGone(WebView v, android.webkit.RenderProcessGoneDetail d) {
                // (a crashed page is dropped, not the app: it's made again on the next call)
                act.runOnUiThread(() -> { emit(e, "gone", null); destroy(e.id); });
                return true;
            }
        });
        w.setWebChromeClient(new WebChromeClient() {
            @Override public void onPermissionRequest(PermissionRequest r) {
                List<String> ok = new ArrayList<>();
                for (String res : r.getResources()) if (PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID.equals(res)) ok.add(res);
                if (ok.isEmpty()) r.deny(); else r.grant(ok.toArray(new String[0]));
            }
            @Override public void onReceivedTitle(WebView v, String t) { title(e); }
            @Override public boolean onCreateWindow(WebView v, boolean dialog, boolean gesture, Message msg) { return popup(e, msg); }
            @Override public void onCloseWindow(WebView v) { }
        });
        hidden.addView(w, 0, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        views.put(id, e);
    }

    @SuppressLint("SetJavaScriptEnabled")
    static void setup(WebView w, String ua) {
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        if (ua != null && !ua.isEmpty()) {
            s.setUserAgentString(ua);
            desktopHints(s, ua);
        }
        // WebViews tell every site the app's name in a header (X-Requested-With): not ours
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            try { WebSettingsCompat.setRequestedWithHeaderOriginAllowList(s, new HashSet<>()); } catch (Exception ignored) {}
        }
        w.setBackgroundColor(Color.WHITE);
    }

    /** Client hints that match a desktop Chrome user agent (sites read these as well as the UA). */
    static void desktopHints(WebSettings s, String ua) {
        if (!ua.contains("Windows NT") || !WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return;
        try {
            java.util.regex.Matcher m = Pattern.compile("Chrome/(\\d+)").matcher(ua);
            String major = m.find() ? m.group(1) : "130";
            List<UserAgentMetadata.BrandVersion> brands = new ArrayList<>();
            brands.add(new UserAgentMetadata.BrandVersion.Builder().setBrand("Google Chrome").setMajorVersion(major).setFullVersion(major + ".0.0.0").build());
            brands.add(new UserAgentMetadata.BrandVersion.Builder().setBrand("Chromium").setMajorVersion(major).setFullVersion(major + ".0.0.0").build());
            brands.add(new UserAgentMetadata.BrandVersion.Builder().setBrand("Not_A Brand").setMajorVersion("24").setFullVersion("24.0.0.0").build());
            UserAgentMetadata md = new UserAgentMetadata.Builder()
                .setBrandVersionList(brands).setFullVersion(major + ".0.0.0")
                .setPlatform("Windows").setPlatformVersion("15.0.0").setArchitecture("x86").setBitness(64)
                .setMobile(false).setModel("").setWow64(false).build();
            WebSettingsCompat.setUserAgentMetadata(s, md);
        } catch (Exception ignored) {}
    }

    private boolean popup(Entry e, Message msg) {
        WebView c = new WebView(act);
        setup(c, e.view.getSettings().getUserAgentString());
        CookieManager.getInstance().setAcceptThirdPartyCookies(c, true);
        final boolean[] checked = { false };
        c.setWebViewClient(new WebViewClient() {
            @Override public void onPageStarted(WebView v, String url, Bitmap f) {
                if (checked[0]) return; checked[0] = true;
                Uri u = Uri.parse(url);
                String host = u.getHost() == null ? "" : u.getHost();
                boolean ok = url.equals("about:blank") || (e.popupHosts != null && "https".equals(u.getScheme()) && e.popupHosts.matcher(host).find());
                if (!ok) { SxPlugin.openExternal(act, url); act.runOnUiThread(() -> closeChild(e)); }
            }
        });
        c.setWebChromeClient(new WebChromeClient() {
            @Override public void onCloseWindow(WebView v) { closeChild(e); }
        });
        if (e.child != null) closeChild(e);
        e.child = c;
        overlay.setVisibility(View.VISIBLE);
        slot.addView(c, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        WebView.WebViewTransport t = (WebView.WebViewTransport) msg.obj;
        t.setWebView(c);
        msg.sendToTarget();
        return true;
    }

    private void closeChild(Entry e) {
        WebView c = e.child; e.child = null;
        if (c == null) return;
        slot.removeView(c);
        try { c.destroy(); } catch (Exception ignored) {}
        if (!anyShown()) overlay.setVisibility(View.GONE);
    }

    private void title(Entry e) {
        if (!e.shown) return;
        String host = "";
        try { host = Uri.parse(e.view.getUrl()).getHost(); } catch (Exception ignored) {}
        bar.setText((e.title.isEmpty() ? "" : e.title + "  ·  ") + (host == null ? "" : host));
    }

    void load(String id, String url) { Entry e = views.get(id); if (e != null) { e.url = url; e.view.loadUrl(url); } }
    void reload(String id) { Entry e = views.get(id); if (e != null) e.view.reload(); }

    void show(String id, String t) {
        Entry e = views.get(id); if (e == null) return;
        if (t != null) e.title = t;
        if (!e.shown) {
            for (Entry o : views.values()) if (o.shown && o != e) hide(o.id, true);
            hidden.removeView(e.view);
            slot.addView(e.view, 0, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            e.shown = true;
        }
        overlay.setVisibility(View.VISIBLE);
        e.view.requestFocus();
        title(e);
    }

    void hide(String id, boolean tell) {
        Entry e = views.get(id); if (e == null || !e.shown) return;
        e.shown = false;
        slot.removeView(e.view);
        hidden.addView(e.view, 0, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (e.child != null) closeChild(e);
        if (!anyShown()) overlay.setVisibility(View.GONE);
        if (tell) emit(e, "hidden", null);
    }

    void destroy(String id) {
        Entry e = views.remove(id); if (e == null) return;
        if (e.child != null) closeChild(e);
        ((ViewGroup) e.view.getParent()).removeView(e.view);
        try { e.view.stopLoading(); e.view.loadUrl("about:blank"); e.view.destroy(); } catch (Exception ignored) {}
        if (!anyShown()) overlay.setVisibility(View.GONE);
    }

    /**
     * Electron's executeJavaScript: the script's value, once its promise (if any) settles. Run as
     * the page's own script (never eval: YouTube Music's pages refuse it). An expression is awaited;
     * statements answer their completion value.
     */
    void exec(String id, String js, boolean expr, com.getcapacitor.PluginCall call) {
        Entry e = views.get(id);
        if (e == null) { call.reject("no such page"); return; }
        if (!expr) {
            e.view.evaluateJavascript(js, v -> {
                JSObject r = new JSObject();
                try { r.put("v", v == null || v.equals("null") ? JSONObject.NULL : new org.json.JSONTokener(v).nextValue()); } catch (Exception x) { r.put("v", JSONObject.NULL); }
                call.resolve(r);
            });
            return;
        }
        int n = seq.incrementAndGet();
        calls.put(n, call);
        String wrapped = "(async()=>{let r;try{const v=await (\n" + js + "\n);r=JSON.stringify({v:v===undefined?null:v})}catch(x){r=JSON.stringify({e:String(x&&x.message||x)})}try{__sxh.done(" + n + ",r)}catch(x){}})();void 0";
        e.view.evaluateJavascript(wrapped, null);
    }

    class Host {
        final Entry e;
        Host(Entry e) { this.e = e; }
        @JavascriptInterface public void done(int n, String json) {
            act.runOnUiThread(() -> {
                com.getcapacitor.PluginCall c = calls.remove(n);
                if (c == null) return;
                try {
                    JSONObject o = new JSONObject(json);
                    if (o.has("e")) { c.reject(o.optString("e")); return; }
                    JSObject r = new JSObject();
                    r.put("v", o.opt("v"));
                    c.resolve(r);
                } catch (Exception x) { c.reject(String.valueOf(x.getMessage())); }
            });
        }
        @JavascriptInterface public void ev(String type, String url) {
            act.runOnUiThread(() -> { if (views.get(e.id) == e) { JSObject d = new JSObject(); d.put("url", url); emit(e, type, d); } });
        }
    }

    /** The bar above a shown page: its address (so you can see it's really that site) and Done. */
    static LinearLayout makeBar(Activity act, TextView label, Button done) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundColor(Color.parseColor("#1f2030"));
        int pad = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 10, act.getResources().getDisplayMetrics());
        row.setPadding(pad, pad / 2, pad / 2, pad / 2);
        label.setTextColor(Color.parseColor("#d8d8e8"));
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        label.setSingleLine(true);
        row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        done.setText("Done");
        done.setAllCaps(false);
        row.addView(done, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    @NonNull static Set<String> none() { return new HashSet<>(); }
}
