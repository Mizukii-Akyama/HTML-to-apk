package com.h2a.template;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Shell app: shows the site from assets/www (or a web address). Settings come from assets/h2a.json. */
public class MainActivity extends Activity {
    private static final int FILE_REQUEST = 1001;

    private WebView web;
    private ValueCallback<Uri[]> fileCallback;
    private JSONObject cfg = new JSONObject();
    private boolean fullscreen;
    private String startHost = "";
    private long lastBack;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            cfg = new JSONObject(readAsset("h2a.json"));
        } catch (Exception ignored) {
        }
        fullscreen = cfg.optBoolean("fullscreen", false);

        String orientation = cfg.optString("orientation", "unspecified");
        if ("portrait".equals(orientation)) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
        } else if ("landscape".equals(orientation)) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        }

        requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = getWindow();
        if (cfg.optBoolean("keepScreenOn", false)) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (cfg.optBoolean("secure", false)) w.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if (fullscreen) {
            w.setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN);
            if (Build.VERSION.SDK_INT >= 28) {
                WindowManager.LayoutParams lp = w.getAttributes();
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                w.setAttributes(lp);
            }
        }

        boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        int bg = parseColor(cfg.optString("backgroundColor", ""), night ? 0xFF121212 : Color.WHITE);
        web = new WebView(this);
        web.setBackgroundColor(bg);
        setContentView(web);

        int bar = parseColor(cfg.optString("statusBarColor", ""), bg);
        if (!fullscreen) {
            w.setStatusBarColor(bar);
            w.setNavigationBarColor(bg);
            int ui = 0;
            if (Build.VERSION.SDK_INT >= 23 && isLight(bar)) ui |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 26 && isLight(bg)) ui |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            web.setSystemUiVisibility(ui);
        }
        if (fullscreen) hideSystemBars();

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setAllowFileAccessFromFileURLs(true);
        s.setAllowUniversalAccessFromFileURLs(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        if (cfg.optBoolean("zoom", false)) {
            s.setSupportZoom(true);
            s.setBuiltInZoomControls(true);
            s.setDisplayZoomControls(false);
        } else {
            s.setSupportZoom(false);
        }
        if (cfg.optBoolean("fixedTextSize", false)) s.setTextZoom(100);
        String ua = cfg.optString("userAgent", "").trim();
        if (!ua.isEmpty()) s.setUserAgentString(s.getUserAgentString() + " " + ua);

        if (cfg.optBoolean("hideScrollbars", false)) {
            web.setVerticalScrollBarEnabled(false);
            web.setHorizontalScrollBarEnabled(false);
        }
        if (cfg.optBoolean("noTextSelect", false)) {
            web.setOnLongClickListener(v -> true);
            web.setLongClickable(false);
            web.setHapticFeedbackEnabled(false);
        }

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                return handle(req.getUrl());
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handle(Uri.parse(url));
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = cb;
                try {
                    startActivityForResult(p.createIntent(), FILE_REQUEST);
                } catch (Exception e) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }
        });

        String url = cfg.optString("url", "").trim();
        String start;
        if (!url.isEmpty()) {
            if (!url.startsWith("http://") && !url.startsWith("https://")) url = "https://" + url;
            start = url;
            String h = Uri.parse(url).getHost();
            startHost = h == null ? "" : h;
        } else {
            start = "file:///android_asset/www/" + encodePath(cfg.optString("start", "index.html"));
        }

        if (savedInstanceState != null) web.restoreState(savedInstanceState);
        else web.loadUrl(start);
    }

    private static int parseColor(String s, int fallback) {
        try {
            return s == null || s.trim().isEmpty() ? fallback : Color.parseColor(s.trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private static boolean isLight(int c) {
        double l = 0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c);
        return l > 160;
    }

    @SuppressWarnings("deprecation")
    private void hideSystemBars() {
        web.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && fullscreen && web != null) hideSystemBars();
    }

    private boolean handle(Uri uri) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme();
        if (scheme.equals("file") || scheme.equals("about") || scheme.equals("data") || scheme.equals("blob")) return false;
        if (scheme.equals("http") || scheme.equals("https")) {
            if (!cfg.optBoolean("extLinks", true)) return false;
            String host = uri.getHost() == null ? "" : uri.getHost();
            if (!startHost.isEmpty() && sameSite(host, startHost)) return false;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (Exception ignored) {
        }
        return true;
    }

    private static boolean sameSite(String a, String b) {
        a = a.startsWith("www.") ? a.substring(4) : a;
        b = b.startsWith("www.") ? b.substring(4) : b;
        return a.equals(b) || a.endsWith("." + b) || b.endsWith("." + a);
    }

    private static String encodePath(String path) {
        StringBuilder sb = new StringBuilder();
        for (String part : path.split("/")) {
            if (sb.length() > 0) sb.append('/');
            sb.append(Uri.encode(part));
        }
        return sb.toString();
    }

    private String readAsset(String name) throws Exception {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == FILE_REQUEST && fileCallback != null) {
            fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data));
            fileCallback = null;
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (web != null) web.saveState(out);
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
            return;
        }
        if (cfg.optBoolean("doubleBackExit", false)) {
            long now = System.currentTimeMillis();
            if (now - lastBack > 2000) {
                lastBack = now;
                Toast.makeText(this, "Нажмите «Назад» ещё раз, чтобы выйти", Toast.LENGTH_SHORT).show();
                return;
            }
        }
        super.onBackPressed();
    }
}
