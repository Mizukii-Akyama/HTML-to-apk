package com.h2a.builder;

import android.content.Context;
import android.graphics.Bitmap;

import com.android.apksig.ApkSigner;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Builds a signed APK from the embedded template, the user's site and settings. */
public final class ApkBuilder {

    public static final class Options {
        public String name;
        public String packageName;
        public String versionName;
        public int versionCode;
        public String startPage;
        public String orientation;
        public boolean fullscreen;
        public boolean externalLinks;
        /** Non-empty: the app opens this web address instead of bundled files. */
        public String url = "";
        public String statusBarColor = "";
        public String backgroundColor = "#FFFFFF";
        public boolean zoom;
        public boolean keepScreenOn;
        public boolean doubleBackExit;
        public boolean noTextSelect;
        public boolean secure;
        public boolean hideScrollbars;
        public boolean fixedTextSize;
        public String userAgent = "";
    }

    private ApkBuilder() {}

    public static void build(Context ctx, File siteDir, List<String> paths, Options o, Bitmap icon, File out)
            throws Exception {
        File work = new File(ctx.getCacheDir(), "work");
        if (!work.isDirectory() && !work.mkdirs()) throw new IllegalStateException("No space in cache");
        File template = new File(work, "template.apk");
        try (InputStream in = ctx.getAssets().open("template.apk");
             OutputStream os = new FileOutputStream(template)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        }

        final Map<String, String> repl = new HashMap<>();
        repl.put("com.h2a.template", o.packageName);
        repl.put("H2A_LABEL_PLACEHOLDER", o.name);
        repl.put("H2A_VERSION_PLACEHOLDER", o.versionName);

        final Map<Integer, byte[]> iconCache = new HashMap<>();
        TemplateRewriter.EntryReplacer replacer = (name, data) -> {
            if (name.equals("AndroidManifest.xml")) return AxmlPatcher.patch(data, repl, o.versionCode);
            // The template's only PNG resources are its launcher icons (release builds rename them).
            if (name.startsWith("res/") && name.endsWith(".png")) {
                int size = pngWidth(data);
                if (size <= 0) size = iconSize(name);
                byte[] png = iconCache.get(size);
                if (png == null) {
                    png = toPng(icon, size);
                    iconCache.put(size, png);
                }
                return png;
            }
            return null;
        };

        Map<String, File> files = new LinkedHashMap<>();
        for (String p : paths) files.put("assets/www/" + p, new File(siteDir, p));

        JSONObject cfg = new JSONObject();
        cfg.put("start", o.startPage);
        cfg.put("orientation", o.orientation);
        cfg.put("fullscreen", o.fullscreen);
        cfg.put("extLinks", o.externalLinks);
        cfg.put("url", o.url);
        cfg.put("statusBarColor", o.statusBarColor);
        cfg.put("backgroundColor", o.backgroundColor);
        cfg.put("zoom", o.zoom);
        cfg.put("keepScreenOn", o.keepScreenOn);
        cfg.put("doubleBackExit", o.doubleBackExit);
        cfg.put("noTextSelect", o.noTextSelect);
        cfg.put("secure", o.secure);
        cfg.put("hideScrollbars", o.hideScrollbars);
        cfg.put("fixedTextSize", o.fixedTextSize);
        cfg.put("userAgent", o.userAgent);
        Map<String, byte[]> bytes = new LinkedHashMap<>();
        bytes.put("assets/h2a.json", cfg.toString().getBytes(StandardCharsets.UTF_8));

        File unsigned = new File(work, "unsigned.apk");
        TemplateRewriter.rewrite(template, unsigned, replacer, files, bytes);
        sign(ctx, unsigned, out);
        //noinspection ResultOfMethodCallIgnored
        unsigned.delete();
    }

    private static void sign(Context ctx, File in, File out) throws Exception {
        byte[] key = readAsset(ctx, "h2a_key.pk8");
        byte[] cert = readAsset(ctx, "h2a_cert.der");
        PrivateKey pk = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(key));
        X509Certificate c = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(cert));
        ApkSigner.SignerConfig sc = new ApkSigner.SignerConfig.Builder("CERT", pk, Collections.singletonList(c)).build();
        if (out.exists()) //noinspection ResultOfMethodCallIgnored
            out.delete();
        new ApkSigner.Builder(Collections.singletonList(sc))
                .setInputApk(in)
                .setOutputApk(out)
                .setV1SigningEnabled(true)
                .setV2SigningEnabled(true)
                .setV3SigningEnabled(false)
                .build()
                .sign();
    }

    static int pngWidth(byte[] png) {
        if (png.length < 24 || png[12] != 'I' || png[13] != 'H' || png[14] != 'D' || png[15] != 'R') return -1;
        int w = ((png[16] & 0xff) << 24) | ((png[17] & 0xff) << 16) | ((png[18] & 0xff) << 8) | (png[19] & 0xff);
        return (w > 0 && w <= 1024) ? w : -1;
    }

    static int iconSize(String name) {
        if (name.contains("-xxxhdpi")) return 192;
        if (name.contains("-xxhdpi")) return 144;
        if (name.contains("-xhdpi")) return 96;
        if (name.contains("-hdpi")) return 72;
        if (name.contains("-mdpi")) return 48;
        return 192;
    }

    private static byte[] toPng(Bitmap src, int size) {
        Bitmap b = Bitmap.createScaledBitmap(src, size, size, true);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.PNG, 100, bo);
        return bo.toByteArray();
    }

    private static byte[] readAsset(Context ctx, String name) throws Exception {
        try (InputStream in = ctx.getAssets().open(name)) {
            return TemplateRewriter.readAll(in);
        }
    }
}
