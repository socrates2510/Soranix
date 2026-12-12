package app.soranix.android;

import android.content.Intent;
import android.content.pm.PackageInfo;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.PermissionRequest;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import com.getcapacitor.BridgeActivity;
import com.getcapacitor.BridgeWebChromeClient;
import com.getcapacitor.BridgeWebViewClient;
import com.getcapacitor.JSObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Soranix's page (the desktop player's own files, served at http://127.0.0.1:8888 like on the
 * desktop) in Capacitor's WebView, with the hidden pages behind it and a layer on top for the
 * ones you need to see (sign-ins, checks).
 */
public class MainActivity extends BridgeActivity {
    static SxFs fs;
    SxWeb web;
    private String pendingLink = "";
    static final String ORIGIN = "http://127.0.0.1:8888";

    static String desktopUa() {
        String major = "140";
        try {
            PackageInfo p = WebView.getCurrentWebViewPackage();
            if (p != null && p.versionName != null) major = p.versionName.split("\\.")[0];
        } catch (Exception ignored) {}
        return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/" + major + ".0.0.0 Safari/537.36";
    }

    @Override public void onCreate(Bundle saved) {
        registerPlugin(SxPlugin.class);
        super.onCreate(saved);
        WebView main = bridge.getWebView();
        main.setBackgroundColor(Color.BLACK);
        main.getSettings().setUserAgentString(desktopUa() + " SoranixAndroid");
        main.getSettings().setMediaPlaybackRequiresUserGesture(false);
        SxWeb.desktopHints(main.getSettings(), desktopUa());

        // the page's synchronous file system (the desktop code's fs), for this page only
        byte[] t = new byte[24]; new SecureRandom().nextBytes(t);
        StringBuilder tok = new StringBuilder(); for (byte b : t) tok.append(String.format("%02x", b));
        fs = new SxFs(this, tok.toString());
        main.addJavascriptInterface(fs, "SxFsNative");
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(main, "window.__sxTok=" + org.json.JSONObject.quote(fs.token) + ";", Collections.singleton(ORIGIN));
        }

        // layers: hidden pages behind the player, shown pages on top
        ViewGroup parent = (ViewGroup) main.getParent();
        FrameLayout hidden = new FrameLayout(this);
        parent.addView(hidden, 0, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.VERTICAL);
        overlay.setBackgroundColor(Color.parseColor("#1f2030"));
        TextView label = new TextView(this); Button done = new Button(this);
        overlay.addView(SxWeb.makeBar(this, label, done), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout slot = new FrameLayout(this);
        overlay.addView(slot, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        overlay.setVisibility(View.GONE);
        overlay.setClickable(true);
        FrameLayout overlayBox = new FrameLayout(this);
        overlayBox.addView(overlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        parent.addView(overlayBox, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlayBox.setClickable(false);
        web = new SxWeb(this, hidden, overlay, slot, label, done, (ev, d) -> { if (SxPlugin.instance != null) SxPlugin.instance.emit(ev, d); });

        // keep everything clear of the status bar, the camera cut-out and the navigation bar
        View root = findViewById(android.R.id.content);
        root.setBackgroundColor(Color.BLACK);
        getWindow().getDecorView().setBackgroundColor(Color.BLACK);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        androidx.core.view.WindowInsetsControllerCompat bars = androidx.core.view.WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        bars.setAppearanceLightStatusBars(false);
        bars.setAppearanceLightNavigationBars(false);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets i = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            v.setPadding(i.left, i.top, i.right, i.bottom);
            return WindowInsetsCompat.CONSUMED;
        });

        bridge.setWebViewClient(new BridgeWebViewClient(bridge) {
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                String host = u.getHost() == null ? "" : u.getHost();
                String path = u.getPath() == null ? "" : u.getPath();
                if ("127.0.0.1".equals(host) && u.getPort() == 8888 && (path.startsWith("/lf/") || path.startsWith("/lf-art/"))) return fs.serve(path, req.getRequestHeaders());
                // Deezer's public lists (similar artists) don't answer web pages: asked from here (as on the desktop)
                if ("api.deezer.com".equals(host) && "GET".equals(req.getMethod())) return proxy(u.toString());
                return super.shouldInterceptRequest(view, req);
            }
            @Override public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail d) {
                // the page's process died (low memory, or a crash): start Soranix's page again rather than the app closing
                recreate();
                return true;
            }
        });
        main.setWebChromeClient(new BridgeWebChromeClient(bridge) {
            @Override public void onPermissionRequest(PermissionRequest r) {
                // Spotify's player needs the DRM module (Widevine) to play
                List<String> ok = new ArrayList<>();
                for (String res : r.getResources()) if (PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID.equals(res)) ok.add(res);
                if (!ok.isEmpty()) { r.grant(ok.toArray(new String[0])); return; }
                super.onPermissionRequest(r);
            }
        });

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (web.closeRequest()) return;
                // the page closes its open menu / dialog, or answers that there was none
                main.evaluateJavascript("window.__sxBack ? __sxBack() : false", v -> {
                    if (!"true".equals(v)) moveTaskToBack(true);   // (and the music keeps playing)
                });
            }
        });
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[] { android.Manifest.permission.POST_NOTIFICATIONS }, 40);
        noteLink(getIntent());
    }

    private WebResourceResponse proxy(String url) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15000); c.setReadTimeout(20000);
            int st = c.getResponseCode();
            InputStream in = st >= 400 ? c.getErrorStream() : c.getInputStream();
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            if (in != null) try (InputStream i = in) { byte[] b = new byte[16384]; int n; while ((n = i.read(b)) > 0) o.write(b, 0, n); }
            Map<String, String> h = new HashMap<>();
            h.put("Access-Control-Allow-Origin", "*");
            String type = c.getContentType() == null ? "application/json" : c.getContentType().split(";")[0];
            return new WebResourceResponse(type, "utf-8", st, st == 200 ? "OK" : "Error", h, new ByteArrayInputStream(o.toByteArray()));
        } catch (Exception e) { return null; }
    }

    // ------------------------------------------------------------ music links (shared, or spotify: links)
    private void noteLink(Intent i) {
        if (i == null) return;
        String text = null;
        if (Intent.ACTION_SEND.equals(i.getAction())) text = i.getStringExtra(Intent.EXTRA_TEXT);
        else if (Intent.ACTION_VIEW.equals(i.getAction()) && i.getData() != null) text = i.getData().toString();
        if (text == null || text.isEmpty()) return;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(spotify:[\\w:]+|https?://\\S+)").matcher(text);
        if (m.find()) text = m.group(1);
        pendingLink = text;
        if (SxPlugin.instance != null) {
            JSObject d = new JSObject(); d.put("type", "open"); d.put("text", text);
            SxPlugin.instance.emit("link", d);
        }
    }
    String takeLink() { String l = pendingLink; pendingLink = ""; return l; }

    @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent); noteLink(intent); }
}
