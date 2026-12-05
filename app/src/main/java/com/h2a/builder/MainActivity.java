package com.h2a.builder;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public class MainActivity extends Activity {
    private static final int REQ_FILES = 1;
    private static final int REQ_DIR = 2;
    private static final int REQ_ICON = 3;
    private static final int REQ_SAVE = 4;

    private static final int ACCENT = 0xFF1F8A4C;
    private static final int INK = 0xFF18211C;
    private static final int MUTED = 0xFF5D6A62;
    private static final int BG = 0xFFF3F5F2;
    private static final int CARD = 0xFFFFFFFF;
    private static final int ERR = 0xFFB42318;

    private static final Pattern PKG = Pattern.compile("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$");
    private static final Set<String> JAVA_KEYWORDS = new HashSet<>(java.util.Arrays.asList((
            "abstract assert boolean break byte case catch char class const continue default do double else enum "
                    + "extends final finally float for goto if implements import instanceof int interface long native new "
                    + "package private protected public return short static strictfp super switch synchronized this throw "
                    + "throws transient try void volatile while true false null").split(" ")));

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private File siteDir;
    private final List<String> sitePaths = new ArrayList<>();
    private Bitmap userIcon;
    private File lastApk;
    private boolean packageEdited = false;
    private boolean busy = false;

    private TextView filesInfo, status;
    private Spinner startPage, orientation;
    private EditText appName, packageName, versionName, versionCode;
    private CheckBox fullscreen, externalLinks;
    private ImageView iconView;
    private Button buildBtn, installBtn, shareBtn, saveBtn;
    private LinearLayout resultRow;
    private int iconColor = ACCENT;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        siteDir = new File(getFilesDir(), "site");
        getWindow().setStatusBarColor(BG);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        setContentView(buildUi());
        worker.execute(() -> {
            scanSite();
            ui.post(this::refreshSite);
        });
        updateIcon();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        worker.shutdown();
    }

    // ------------------------------------------------------------------ UI

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(20), dp(16), dp(32));
        scroll.addView(root);

        TextView title = text("HTML → APK", 28, INK, true);
        root.addView(title);
        TextView lead = text("Выберите сайт, задайте название и иконку и получите готовое приложение.", 15, MUTED, false);
        lead.setPadding(0, dp(4), 0, dp(16));
        root.addView(lead);

        // 1. Site
        LinearLayout c1 = card(root, "1. Сайт");
        LinearLayout pick = row();
        Button pickFiles = button("Файлы или ZIP", false);
        pickFiles.setOnClickListener(v -> pickFiles());
        Button pickDir = button("Папка", false);
        pickDir.setOnClickListener(v -> pickFolder());
        pick.addView(pickFiles, weight());
        pick.addView(space(8));
        pick.addView(pickDir, weight());
        c1.addView(pick);
        filesInfo = text("", 14, MUTED, false);
        filesInfo.setPadding(0, dp(10), 0, dp(6));
        c1.addView(filesInfo);
        c1.addView(label("Стартовая страница"));
        startPage = new Spinner(this);
        c1.addView(startPage);

        // 2. App
        LinearLayout c2 = card(root, "2. Приложение");
        c2.addView(label("Название"));
        appName = edit("Мой сайт", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        c2.addView(appName);
        c2.addView(label("ID пакета (латиница, через точку)"));
        packageName = edit("com.myapp.moysait", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        packageName.setTypeface(Typeface.MONOSPACE);
        c2.addView(packageName);

        LinearLayout ver = row();
        LinearLayout v1 = col();
        v1.addView(label("Версия"));
        versionName = edit("1.0", InputType.TYPE_CLASS_TEXT);
        v1.addView(versionName);
        LinearLayout v2 = col();
        v2.addView(label("Номер сборки"));
        versionCode = edit("1", InputType.TYPE_CLASS_NUMBER);
        v2.addView(versionCode);
        ver.addView(v1, weight());
        ver.addView(space(12));
        ver.addView(v2, weight());
        c2.addView(ver);

        c2.addView(label("Ориентация экрана"));
        orientation = new Spinner(this);
        ArrayAdapter<String> oa = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"Как повёрнут телефон", "Только вертикально", "Только горизонтально"});
        orientation.setAdapter(oa);
        c2.addView(orientation);

        fullscreen = check("На весь экран (без строки состояния)", false);
        c2.addView(fullscreen);
        externalLinks = check("Внешние ссылки открывать в браузере", true);
        c2.addView(externalLinks);

        c2.addView(label("Иконка"));
        LinearLayout iconRow = row();
        iconRow.setGravity(Gravity.CENTER_VERTICAL);
        iconView = new ImageView(this);
        iconRow.addView(iconView, new LinearLayout.LayoutParams(dp(64), dp(64)));
        iconRow.addView(space(12));
        LinearLayout iconBtns = col();
        Button pickIcon = button("Выбрать картинку", false);
        pickIcon.setOnClickListener(v -> pickIcon());
        iconBtns.addView(pickIcon);
        Button color = button("Другой цвет", false);
        color.setOnClickListener(v -> {
            int[] palette = {0xFF1F8A4C, 0xFF2563EB, 0xFFDC2626, 0xFF7C3AED, 0xFFEA580C, 0xFF0F766E, 0xFF111827, 0xFFDB2777};
            int i = 0;
            for (int k = 0; k < palette.length; k++) if (palette[k] == iconColor) i = k;
            iconColor = palette[(i + 1) % palette.length];
            userIcon = null;
            updateIcon();
        });
        iconBtns.addView(color);
        iconRow.addView(iconBtns, weight());
        c2.addView(iconRow);

        // 3. Build
        LinearLayout c3 = card(root, "3. Сборка");
        buildBtn = button("Создать APK", true);
        buildBtn.setOnClickListener(v -> startBuild());
        c3.addView(buildBtn);
        status = text("", 14, MUTED, false);
        status.setPadding(0, dp(10), 0, 0);
        c3.addView(status);
        resultRow = col();
        resultRow.setVisibility(View.GONE);
        installBtn = button("Установить", true);
        installBtn.setOnClickListener(v -> install());
        resultRow.addView(installBtn);
        LinearLayout r2 = row();
        r2.setPadding(0, dp(8), 0, 0);
        saveBtn = button("Сохранить", false);
        saveBtn.setOnClickListener(v -> saveAs());
        shareBtn = button("Отправить", false);
        shareBtn.setOnClickListener(v -> share());
        r2.addView(saveBtn, weight());
        r2.addView(space(8));
        r2.addView(shareBtn, weight());
        resultRow.addView(r2);
        resultRow.setPadding(0, dp(12), 0, 0);
        c3.addView(resultRow);

        appName.addTextChangedListener(new SimpleWatcher(() -> {
            if (!packageEdited) {
                packageName.setTag("auto");
                packageName.setText("com.myapp." + slug(appName.getText().toString()));
                packageName.setTag(null);
            }
            if (userIcon == null) updateIcon();
        }));
        packageName.addTextChangedListener(new SimpleWatcher(() -> {
            if (packageName.getTag() == null) packageEdited = true;
        }));
        return scroll;
    }

    private LinearLayout card(LinearLayout parent, String title) {
        LinearLayout c = col();
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), 0xFFDFE5DF);
        c.setBackground(bg);
        c.setPadding(dp(16), dp(16), dp(16), dp(16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(14);
        parent.addView(c, lp);
        TextView t = text(title, 18, INK, true);
        t.setPadding(0, 0, 0, dp(10));
        c.addView(t);
        return c;
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView label(String s) {
        TextView t = text(s, 13, MUTED, true);
        t.setPadding(0, dp(10), 0, dp(2));
        return t;
    }

    private EditText edit(String value, int type) {
        EditText e = new EditText(this);
        e.setText(value);
        e.setInputType(type);
        e.setSingleLine(true);
        e.setTextColor(INK);
        return e;
    }

    private CheckBox check(String s, boolean on) {
        CheckBox c = new CheckBox(this);
        c.setText(s);
        c.setTextColor(INK);
        c.setChecked(on);
        c.setPadding(dp(4), dp(8), 0, dp(8));
        return c;
    }

    private Button button(String s, boolean primary) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(15);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        if (primary) {
            bg.setColor(ACCENT);
            b.setTextColor(Color.WHITE);
        } else {
            bg.setColor(CARD);
            bg.setStroke(dp(1), 0xFFC9D3CB);
            b.setTextColor(INK);
        }
        b.setBackground(bg);
        b.setMinHeight(dp(48));
        return b;
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        return l;
    }

    private LinearLayout col() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    private View space(int w) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(w), 1));
        return v;
    }

    private void setStatus(String s, boolean error) {
        status.setText(s);
        status.setTextColor(error ? ERR : MUTED);
    }

    private static final class SimpleWatcher implements TextWatcher {
        private final Runnable r;

        SimpleWatcher(Runnable r) {
            this.r = r;
        }

        @Override
        public void beforeTextChanged(CharSequence s, int a, int b, int c) {
        }

        @Override
        public void onTextChanged(CharSequence s, int a, int b, int c) {
        }

        @Override
        public void afterTextChanged(Editable s) {
            r.run();
        }
    }

    // ------------------------------------------------------------------ icon

    private void updateIcon() {
        iconView.setImageBitmap(currentIcon());
    }

    private Bitmap currentIcon() {
        if (userIcon != null) return userIcon;
        int s = 512;
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(iconColor);
        c.drawRoundRect(0, 0, s, s, s * 0.22f, s * 0.22f, bg);
        String name = appName == null ? "" : appName.getText().toString().trim();
        String letter = name.isEmpty() ? "A" : name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase(Locale.ROOT);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        p.setTextSize(s * 0.55f);
        p.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        p.setTextAlign(Paint.Align.CENTER);
        Rect r = new Rect();
        p.getTextBounds(letter, 0, letter.length(), r);
        c.drawText(letter, s / 2f, s / 2f + r.height() / 2f, p);
        return b;
    }

    private Bitmap squareIcon(Bitmap src) {
        int m = Math.min(src.getWidth(), src.getHeight());
        Bitmap sq = Bitmap.createBitmap(src, (src.getWidth() - m) / 2, (src.getHeight() - m) / 2, m, m);
        return Bitmap.createScaledBitmap(sq, 512, 512, true);
    }

    // ------------------------------------------------------------------ picking

    private void pickFiles() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startSafely(i, REQ_FILES);
    }

    private void pickFolder() {
        startSafely(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_DIR);
    }

    private void pickIcon() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("image/*");
        startSafely(i, REQ_ICON);
    }

    private void saveAs() {
        if (lastApk == null) return;
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(ApkProvider.MIME);
        i.putExtra(Intent.EXTRA_TITLE, lastApk.getName());
        startSafely(i, REQ_SAVE);
    }

    private void startSafely(Intent i, int req) {
        try {
            startActivityForResult(i, req);
        } catch (Exception e) {
            setStatus("Не нашлось приложения для выбора файлов.", true);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;

        if (requestCode == REQ_ICON && data.getData() != null) {
            try (InputStream in = getContentResolver().openInputStream(data.getData())) {
                Bitmap b = BitmapFactory.decodeStream(in);
                if (b == null) throw new IOException();
                userIcon = squareIcon(b);
                updateIcon();
            } catch (Exception e) {
                setStatus("Не удалось открыть картинку.", true);
            }
            return;
        }

        if (requestCode == REQ_SAVE && data.getData() != null) {
            Uri target = data.getData();
            worker.execute(() -> {
                try (InputStream in = new FileInputStream(lastApk);
                     OutputStream out = getContentResolver().openOutputStream(target)) {
                    copy(in, out);
                    ui.post(() -> setStatus("APK сохранён.", false));
                } catch (Exception e) {
                    ui.post(() -> setStatus("Не удалось сохранить: " + e.getMessage(), true));
                }
            });
            return;
        }

        if (requestCode == REQ_FILES || requestCode == REQ_DIR) {
            final List<Uri> uris = new ArrayList<>();
            final Uri tree = requestCode == REQ_DIR ? data.getData() : null;
            if (tree == null) {
                ClipData clip = data.getClipData();
                if (clip != null) for (int k = 0; k < clip.getItemCount(); k++) uris.add(clip.getItemAt(k).getUri());
                else if (data.getData() != null) uris.add(data.getData());
            }
            setStatus("Загружаю файлы…", false);
            worker.execute(() -> {
                String err = null;
                try {
                    deleteRecursive(siteDir);
                    //noinspection ResultOfMethodCallIgnored
                    siteDir.mkdirs();
                    if (tree != null) importTree(tree);
                    else importUris(uris);
                    flattenSingleRoot();
                } catch (Exception e) {
                    err = "Не удалось загрузить: " + e.getMessage();
                }
                scanSite();
                final String fErr = err;
                ui.post(() -> {
                    refreshSite();
                    if (fErr != null) setStatus(fErr, true);
                    else setStatus("", false);
                });
            });
        }
    }

    private void importUris(List<Uri> uris) throws IOException {
        if (uris.size() == 1 && displayName(uris.get(0)).toLowerCase(Locale.ROOT).endsWith(".zip")) {
            unzip(uris.get(0));
            return;
        }
        for (Uri u : uris) {
            try (InputStream in = getContentResolver().openInputStream(u);
                 OutputStream out = new FileOutputStream(new File(siteDir, safeName(displayName(u))))) {
                copy(in, out);
            }
        }
    }

    private void importTree(Uri tree) throws IOException {
        walkTree(tree, DocumentsContract.getTreeDocumentId(tree), "");
    }

    private void walkTree(Uri tree, String parentId, String prefix) throws IOException {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId);
        String[] cols = {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE};
        List<String[]> items = new ArrayList<>();
        try (Cursor c = getContentResolver().query(children, cols, null, null, null)) {
            if (c == null) return;
            while (c.moveToNext()) items.add(new String[]{c.getString(0), c.getString(1), c.getString(2)});
        }
        for (String[] it : items) {
            String name = safeName(it[1]);
            if (name.startsWith(".")) continue;
            if (DocumentsContract.Document.MIME_TYPE_DIR.equals(it[2])) {
                walkTree(tree, it[0], prefix + name + "/");
            } else {
                File f = new File(siteDir, prefix + name);
                //noinspection ResultOfMethodCallIgnored
                f.getParentFile().mkdirs();
                try (InputStream in = getContentResolver().openInputStream(
                        DocumentsContract.buildDocumentUriUsingTree(tree, it[0]));
                     OutputStream out = new FileOutputStream(f)) {
                    copy(in, out);
                }
            }
        }
    }

    private void unzip(Uri zip) throws IOException {
        String base = siteDir.getCanonicalPath() + File.separator;
        try (ZipInputStream zin = new ZipInputStream(getContentResolver().openInputStream(zip))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                String n = e.getName().replace('\\', '/');
                if (e.isDirectory() || n.startsWith("__MACOSX/") || n.endsWith(".DS_Store")) continue;
                File f = new File(siteDir, n);
                if (!f.getCanonicalPath().startsWith(base)) continue;
                //noinspection ResultOfMethodCallIgnored
                f.getParentFile().mkdirs();
                try (OutputStream out = new FileOutputStream(f)) {
                    copy(zin, out);
                }
            }
        }
    }

    /** A zip with a single top folder: use that folder as the site root. */
    private void flattenSingleRoot() throws IOException {
        File[] top = siteDir.listFiles();
        if (top == null || top.length != 1 || !top[0].isDirectory()) return;
        File tmp = new File(getFilesDir(), "site_tmp");
        deleteRecursive(tmp);
        if (!top[0].renameTo(tmp)) throw new IOException("rename failed");
        deleteRecursive(siteDir);
        if (!tmp.renameTo(siteDir)) throw new IOException("rename failed");
    }

    private String displayName(Uri u) {
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (Exception ignored) {
        }
        String last = u.getLastPathSegment();
        return last == null ? "file" : last.substring(last.lastIndexOf('/') + 1);
    }

    private static String safeName(String n) {
        n = n.replace('/', '_').replace('\\', '_');
        if (n.equals("..") || n.equals(".") || n.isEmpty()) n = "file";
        return n;
    }

    // ------------------------------------------------------------------ site state

    private void scanSite() {
        List<String> found = new ArrayList<>();
        if (siteDir.isDirectory()) collect(siteDir, "", found);
        Collections.sort(found);
        synchronized (sitePaths) {
            sitePaths.clear();
            sitePaths.addAll(found);
        }
    }

    private void collect(File dir, String prefix, List<String> out) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) collect(f, prefix + f.getName() + "/", out);
            else out.add(prefix + f.getName());
        }
    }

    private void refreshSite() {
        List<String> htmls = new ArrayList<>();
        int count;
        synchronized (sitePaths) {
            count = sitePaths.size();
            for (String p : sitePaths) {
                String l = p.toLowerCase(Locale.ROOT);
                if (l.endsWith(".html") || l.endsWith(".htm")) htmls.add(p);
            }
        }
        Collections.sort(htmls, (a, b) -> {
            boolean ai = a.equalsIgnoreCase("index.html"), bi = b.equalsIgnoreCase("index.html");
            if (ai != bi) return ai ? -1 : 1;
            int d = a.split("/").length - b.split("/").length;
            return d != 0 ? d : a.compareTo(b);
        });
        startPage.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, htmls));
        if (count == 0) {
            filesInfo.setText("Сайт ещё не выбран. Подойдёт один HTML-файл, несколько файлов, ZIP-архив или папка.");
        } else if (htmls.isEmpty()) {
            filesInfo.setText("Загружено файлов: " + count + ". Среди них нет HTML-страницы.");
        } else {
            filesInfo.setText("Загружено файлов: " + count + ", HTML-страниц: " + htmls.size() + ".");
        }
    }

    // ------------------------------------------------------------------ build

    private void startBuild() {
        if (busy) return;
        String name = appName.getText().toString().trim();
        String pkg = packageName.getText().toString().trim();
        Object start = startPage.getSelectedItem();
        if (start == null) {
            setStatus("Сначала выберите сайт с HTML-страницей.", true);
            return;
        }
        if (name.isEmpty()) {
            setStatus("Введите название приложения.", true);
            appName.requestFocus();
            return;
        }
        if (!validPackage(pkg)) {
            setStatus("ID пакета: только маленькие латинские буквы, цифры и _, минимум две части через точку. Например com.myapp.game", true);
            packageName.requestFocus();
            return;
        }
        int code;
        try {
            code = Integer.parseInt(versionCode.getText().toString().trim());
            if (code < 1) throw new NumberFormatException();
        } catch (NumberFormatException e) {
            setStatus("Номер сборки должен быть целым числом больше нуля.", true);
            return;
        }

        final ApkBuilder.Options o = new ApkBuilder.Options();
        o.name = name;
        o.packageName = pkg;
        o.versionName = versionName.getText().toString().trim().isEmpty() ? "1.0" : versionName.getText().toString().trim();
        o.versionCode = code;
        o.startPage = start.toString();
        o.orientation = new String[]{"unspecified", "portrait", "landscape"}[orientation.getSelectedItemPosition()];
        o.fullscreen = fullscreen.isChecked();
        o.externalLinks = externalLinks.isChecked();
        final Bitmap icon = currentIcon();
        final List<String> paths;
        synchronized (sitePaths) {
            paths = new ArrayList<>(sitePaths);
        }

        busy = true;
        buildBtn.setEnabled(false);
        resultRow.setVisibility(View.GONE);
        setStatus("Собираю APK…", false);
        worker.execute(() -> {
            try {
                File outDir = ApkProvider.outDir(this);
                File[] old = outDir.listFiles();
                if (old != null) for (File f : old) //noinspection ResultOfMethodCallIgnored
                    f.delete();
                File out = new File(outDir, fileName(name, o.versionName));
                ApkBuilder.build(this, siteDir, paths, o, icon, out);
                ui.post(() -> {
                    lastApk = out;
                    busy = false;
                    buildBtn.setEnabled(true);
                    resultRow.setVisibility(View.VISIBLE);
                    setStatus("Готово: " + out.getName() + " (" + (out.length() / 1024) + " КБ)", false);
                });
            } catch (Throwable e) {
                final String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                ui.post(() -> {
                    busy = false;
                    buildBtn.setEnabled(true);
                    setStatus("Ошибка сборки: " + msg, true);
                });
            }
        });
    }

    private static boolean validPackage(String p) {
        if (!PKG.matcher(p).matches()) return false;
        for (String s : p.split("\\.")) if (JAVA_KEYWORDS.contains(s)) return false;
        return true;
    }

    private static String fileName(String name, String version) {
        String n = name.replaceAll("[^\\p{L}\\p{N} ._-]", "").trim();
        if (n.isEmpty()) n = "app";
        String v = version.replaceAll("[^A-Za-z0-9._-]", "");
        return n + (v.isEmpty() ? "" : " " + v) + ".apk";
    }

    private void install() {
        if (lastApk == null) return;
        if (!getPackageManager().canRequestPackageInstalls()) {
            setStatus("Разрешите этому приложению устанавливать приложения и нажмите «Установить» ещё раз.", false);
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) {
            }
            return;
        }
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(ApkProvider.uriFor(lastApk), ApkProvider.MIME);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
        } catch (Exception e) {
            setStatus("Не удалось открыть установщик: " + e.getMessage(), true);
        }
    }

    private void share() {
        if (lastApk == null) return;
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType(ApkProvider.MIME);
        Uri u = ApkProvider.uriFor(lastApk);
        i.putExtra(Intent.EXTRA_STREAM, u);
        i.setClipData(ClipData.newRawUri(lastApk.getName(), u));
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(i, "Отправить APK"));
        } catch (Exception e) {
            setStatus("Не удалось отправить: " + e.getMessage(), true);
        }
    }

    // ------------------------------------------------------------------ utils

    private static final Map<Character, String> TR = new HashMap<>();

    static {
        String[][] t = {{"а", "a"}, {"б", "b"}, {"в", "v"}, {"г", "g"}, {"д", "d"}, {"е", "e"}, {"ё", "e"}, {"ж", "zh"},
                {"з", "z"}, {"и", "i"}, {"й", "y"}, {"к", "k"}, {"л", "l"}, {"м", "m"}, {"н", "n"}, {"о", "o"}, {"п", "p"},
                {"р", "r"}, {"с", "s"}, {"т", "t"}, {"у", "u"}, {"ф", "f"}, {"х", "h"}, {"ц", "ts"}, {"ч", "ch"},
                {"ш", "sh"}, {"щ", "sch"}, {"ъ", ""}, {"ы", "y"}, {"ь", ""}, {"э", "e"}, {"ю", "yu"}, {"я", "ya"}};
        for (String[] p : t) TR.put(p[0].charAt(0), p[1]);
    }

    static String slug(String s) {
        StringBuilder sb = new StringBuilder();
        for (char ch : s.toLowerCase(Locale.ROOT).toCharArray()) {
            String r = TR.get(ch);
            if (r != null) sb.append(r);
            else if ((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')) sb.append(ch);
        }
        String o = sb.toString();
        if (o.isEmpty()) o = "app";
        if (Character.isDigit(o.charAt(0))) o = "a" + o;
        if (JAVA_KEYWORDS.contains(o)) o = o + "app";
        return o.length() > 30 ? o.substring(0, 30) : o;
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        if (in == null || out == null) throw new IOException("Файл недоступен");
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }

    private static void deleteRecursive(File f) {
        if (!f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
