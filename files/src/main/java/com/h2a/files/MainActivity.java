package com.h2a.files;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

public class MainActivity extends Activity {

    // ------------------------------------------------------------------ model

    private static final int KIND_VOLUME = 0;
    private static final int KIND_SHORTCUT = 1;
    private static final int KIND_ITEM = 2;

    private static final class Entry {
        File file;
        String title;
        String sub;
        int kind;
        boolean dir;
        long size;
        long modified;
        boolean sd;
    }

    private static final int REQ_PERM = 10;

    // palette (from system theme)
    private boolean dark;
    private int accent, accentSoft, ink, muted, bg, card, line, danger;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService searchIo = Executors.newSingleThreadExecutor();
    private final ExecutorService thumbIo = Executors.newFixedThreadPool(2);
    private final LruCache<String, Bitmap> thumbs = new LruCache<>(120);
    private final Map<String, Bitmap> icons = new HashMap<>();
    private final SimpleDateFormat dateFmt = new SimpleDateFormat("dd.MM.yyyy HH:mm", new Locale("ru"));
    private SharedPreferences prefs;

    private File current; // null = home screen
    private final List<Entry> entries = new ArrayList<>();
    private final Set<File> selected = new LinkedHashSet<>();
    private List<File> clip = new ArrayList<>();
    private boolean clipCut;
    private int sortMode; // 0 name, 1 date, 2 size
    private boolean sortDesc, showHidden;
    private boolean searching;
    private int searchGen;
    private int loadGen;
    private boolean busy;

    private TextView titleView, pathView, emptyView, pasteInfo;
    private ImageButton backBtn, searchBtn, sortBtn, moreBtn;
    private EditText searchField;
    private ListView list;
    private Adapter adapter;
    private LinearLayout permissionView, selectionBar, pasteBar, normalTools;

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        if (dark) {
            accent = 0xFF7AA7FF; accentSoft = 0xFF1E2A44; ink = 0xFFE7EAF0; muted = 0xFF9AA3B2;
            bg = 0xFF111317; card = 0xFF1A1D23; line = 0xFF2A2F38; danger = 0xFFFF8A7A;
        } else {
            accent = 0xFF2563EB; accentSoft = 0xFFE3ECFD; ink = 0xFF161A20; muted = 0xFF5F6878;
            bg = 0xFFF5F6F8; card = 0xFFFFFFFF; line = 0xFFE1E4EA; danger = 0xFFC62828;
        }
        prefs = getSharedPreferences("files", MODE_PRIVATE);
        sortMode = prefs.getInt("sort", 0);
        sortDesc = prefs.getBoolean("desc", false);
        showHidden = prefs.getBoolean("hidden", false);

        getWindow().setStatusBarColor(bg);
        getWindow().setNavigationBarColor(bg);
        if (!dark) getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);

        setContentView(buildUi());

        String saved = savedInstanceState != null ? savedInstanceState.getString("current") : null;
        if (hasAccess()) {
            if (saved != null && new File(saved).isDirectory()) openDir(new File(saved));
            else showHome();
        } else {
            showPermission();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (permissionView.getVisibility() == View.VISIBLE && hasAccess()) {
            permissionView.setVisibility(View.GONE);
            showHome();
        } else if (hasAccess() && !searching && !busy) {
            reload();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (current != null) out.putString("current", current.getAbsolutePath());
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        io.shutdown();
        searchIo.shutdownNow();
        thumbIo.shutdownNow();
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (!selected.isEmpty()) {
            clearSelection();
            return;
        }
        if (searching) {
            closeSearch();
            return;
        }
        if (current != null) {
            goUp();
            return;
        }
        super.onBackPressed();
    }

    // ------------------------------------------------------------------ permission

    private boolean hasAccess() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                } catch (Exception ignored) {
                    toast("Откройте Настройки → Приложения → Файлы → Доступ ко всем файлам");
                }
            }
        } else {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_PERM);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (hasAccess()) {
            permissionView.setVisibility(View.GONE);
            showHome();
        }
    }

    private void showPermission() {
        list.setVisibility(View.GONE);
        emptyView.setVisibility(View.GONE);
        permissionView.setVisibility(View.VISIBLE);
        titleView.setText("Файлы");
        pathView.setText("");
    }

    // ------------------------------------------------------------------ UI

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private View buildUi() {
        LinearLayout root = col();
        root.setBackgroundColor(bg);

        // top bar
        LinearLayout top = row();
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(4), dp(8), dp(4), dp(8));
        backBtn = iconButton("back");
        backBtn.setOnClickListener(v -> {
            if (!selected.isEmpty()) clearSelection();
            else if (searching) closeSearch();
            else goUp();
        });
        top.addView(backBtn);
        LinearLayout titles = col();
        titles.setPadding(dp(8), 0, dp(4), 0);
        titleView = text("Файлы", 20, ink, true);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        pathView = text("", 12, muted, false);
        pathView.setSingleLine(true);
        pathView.setEllipsize(TextUtils.TruncateAt.START);
        titles.addView(titleView);
        titles.addView(pathView);
        top.addView(titles, weight());
        normalTools = row();
        searchBtn = iconButton("search");
        searchBtn.setOnClickListener(v -> openSearch());
        sortBtn = iconButton("sort");
        sortBtn.setOnClickListener(this::showSortMenu);
        moreBtn = iconButton("more");
        moreBtn.setOnClickListener(this::showMoreMenu);
        normalTools.addView(searchBtn);
        normalTools.addView(sortBtn);
        normalTools.addView(moreBtn);
        top.addView(normalTools);
        root.addView(top);

        searchField = new EditText(this);
        searchField.setHint("Поиск в этой папке и вложенных");
        searchField.setSingleLine(true);
        searchField.setInputType(InputType.TYPE_CLASS_TEXT);
        searchField.setTextColor(ink);
        searchField.setHintTextColor(muted);
        searchField.setVisibility(View.GONE);
        LinearLayout.LayoutParams slp = matchWrap();
        slp.leftMargin = dp(12);
        slp.rightMargin = dp(12);
        root.addView(searchField, slp);
        searchField.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                runSearch(s.toString().trim());
            }
        });

        // content
        LinearLayout content = col();
        list = new ListView(this);
        list.setDivider(null);
        list.setSelector(new GradientDrawable());
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, dp(8));
        adapter = new Adapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> onRowClick(entries.get(pos)));
        list.setOnItemLongClickListener((p, v, pos, id) -> onRowLongClick(entries.get(pos)));
        content.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        emptyView = text("Папка пуста", 15, muted, false);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(dp(24), dp(48), dp(24), dp(48));
        emptyView.setVisibility(View.GONE);
        content.addView(emptyView, matchWrap());

        permissionView = col();
        permissionView.setGravity(Gravity.CENTER_HORIZONTAL);
        permissionView.setPadding(dp(24), dp(48), dp(24), dp(24));
        TextView pt = text("Нужен доступ к файлам", 20, ink, true);
        pt.setGravity(Gravity.CENTER);
        permissionView.addView(pt, matchWrap());
        TextView pd = text("Чтобы показывать, копировать и удалять файлы, разрешите приложению «Файлы» доступ ко всем файлам.",
                15, muted, false);
        pd.setGravity(Gravity.CENTER);
        pd.setPadding(0, dp(8), 0, dp(20));
        permissionView.addView(pd, matchWrap());
        Button grant = button("Разрешить доступ", true);
        grant.setOnClickListener(v -> requestAccess());
        permissionView.addView(grant, matchWrap());
        permissionView.setVisibility(View.GONE);
        content.addView(permissionView, matchWrap());
        root.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // paste bar
        pasteBar = bottomBar();
        pasteInfo = text("", 14, ink, false);
        pasteBar.addView(pasteInfo, weight());
        Button cancelPaste = button("Отмена", false);
        cancelPaste.setOnClickListener(v -> {
            clip = new ArrayList<>();
            updateBars();
        });
        pasteBar.addView(cancelPaste);
        pasteBar.addView(space(8));
        Button paste = button("Вставить", true);
        paste.setOnClickListener(v -> paste());
        pasteBar.addView(paste);
        root.addView(pasteBar, matchWrap());

        // selection bar
        selectionBar = bottomBar();
        selectionBar.setPadding(dp(8), dp(8), dp(8), dp(8));
        String[] labels = {"Копировать", "Вырезать", "Удалить", "Ещё"};
        for (int i = 0; i < labels.length; i++) {
            Button b = flatButton(labels[i], i == 2 ? danger : ink);
            final int idx = i;
            b.setOnClickListener(v -> {
                if (idx == 0) toClipboard(false);
                else if (idx == 1) toClipboard(true);
                else if (idx == 2) confirmDelete();
                else showSelectionMenu(v);
            });
            selectionBar.addView(b, weight());
        }
        root.addView(selectionBar, matchWrap());

        updateBars();
        return root;
    }

    private LinearLayout bottomBar() {
        LinearLayout b = row();
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(dp(16), dp(10), dp(12), dp(10));
        GradientDrawable d = new GradientDrawable();
        d.setColor(card);
        d.setStroke(dp(1), line);
        b.setBackground(d);
        b.setVisibility(View.GONE);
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

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private View space(int w) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(w), 1));
        return v;
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private Button button(String s, boolean primary) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(15);
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(10));
        if (primary) {
            d.setColor(accent);
            b.setTextColor(dark ? 0xFF0B1220 : Color.WHITE);
        } else {
            d.setColor(card);
            d.setStroke(dp(1), line);
            b.setTextColor(ink);
        }
        b.setBackground(d);
        b.setMinHeight(dp(44));
        b.setPadding(dp(16), 0, dp(16), 0);
        return b;
    }

    private Button flatButton(String s, int color) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTextColor(color);
        b.setBackground(null);
        b.setMinHeight(dp(44));
        b.setPadding(0, 0, 0, 0);
        return b;
    }

    private ImageButton iconButton(String kind) {
        ImageButton b = new ImageButton(this);
        b.setImageBitmap(glyph(kind));
        b.setBackground(null);
        b.setPadding(dp(10), dp(10), dp(10), dp(10));
        b.setContentDescription(kind);
        return b;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------------ glyphs and icons

    private Bitmap glyph(String kind) {
        int s = dp(24);
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(ink);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(s * 0.09f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        float u = s / 24f;
        switch (kind) {
            case "back": {
                Path path = new Path();
                path.moveTo(14 * u, 5 * u);
                path.lineTo(7 * u, 12 * u);
                path.lineTo(14 * u, 19 * u);
                c.drawPath(path, p);
                c.drawLine(7 * u, 12 * u, 20 * u, 12 * u, p);
                break;
            }
            case "search":
                c.drawCircle(10 * u, 10 * u, 6 * u, p);
                c.drawLine(14.5f * u, 14.5f * u, 20 * u, 20 * u, p);
                break;
            case "sort":
                c.drawLine(4 * u, 7 * u, 20 * u, 7 * u, p);
                c.drawLine(4 * u, 12 * u, 15 * u, 12 * u, p);
                c.drawLine(4 * u, 17 * u, 10 * u, 17 * u, p);
                break;
            default: {
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(12 * u, 5 * u, 2 * u, p);
                c.drawCircle(12 * u, 12 * u, 2 * u, p);
                c.drawCircle(12 * u, 19 * u, 2 * u, p);
            }
        }
        return b;
    }

    private static String ext(File f) {
        String n = f.getName();
        int d = n.lastIndexOf('.');
        return d > 0 && d < n.length() - 1 ? n.substring(d + 1).toLowerCase(Locale.ROOT) : "";
    }

    private static boolean isImage(String e) {
        return e.equals("jpg") || e.equals("jpeg") || e.equals("png") || e.equals("webp") || e.equals("gif") || e.equals("bmp")
                || e.equals("heic") || e.equals("heif");
    }

    private int colorFor(String e) {
        if (isImage(e)) return 0xFF16A34A;
        switch (e) {
            case "mp4": case "mkv": case "avi": case "mov": case "webm": case "3gp": return 0xFF7C3AED;
            case "mp3": case "wav": case "ogg": case "m4a": case "flac": case "aac": case "opus": return 0xFFEA580C;
            case "zip": case "rar": case "7z": case "tar": case "gz": return 0xFF92400E;
            case "apk": return 0xFF059669;
            case "pdf": return 0xFFDC2626;
            case "doc": case "docx": case "odt": case "rtf": return 0xFF2563EB;
            case "xls": case "xlsx": case "csv": case "ods": return 0xFF15803D;
            case "ppt": case "pptx": return 0xFFC2410C;
            case "html": case "htm": case "js": case "css": case "json": case "xml": case "java": case "py": return 0xFF0E7490;
            default: return 0xFF64748B;
        }
    }

    private Bitmap iconFor(Entry e) {
        String key;
        if (e.kind == KIND_VOLUME) key = e.sd ? "sd" : "phone";
        else if (e.dir) key = "folder";
        else key = "file:" + ext(e.file);
        Bitmap cached = icons.get(key);
        if (cached != null) return cached;

        int s = dp(44);
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float u = s / 44f;
        if (key.equals("folder")) {
            p.setColor(0xFFF2B53A);
            c.drawRoundRect(new RectF(5 * u, 9 * u, 22 * u, 17 * u), 3 * u, 3 * u, p);
            p.setColor(0xFFF7C64F);
            c.drawRoundRect(new RectF(5 * u, 13 * u, 39 * u, 36 * u), 4 * u, 4 * u, p);
        } else if (key.equals("phone") || key.equals("sd")) {
            p.setColor(accentSoft);
            c.drawRoundRect(new RectF(0, 0, s, s), 12 * u, 12 * u, p);
            p.setColor(accent);
            if (key.equals("phone")) {
                c.drawRoundRect(new RectF(14 * u, 8 * u, 30 * u, 36 * u), 3 * u, 3 * u, p);
                p.setColor(accentSoft);
                c.drawRect(16 * u, 11 * u, 28 * u, 31 * u, p);
            } else {
                Path path = new Path();
                path.moveTo(14 * u, 8 * u);
                path.lineTo(26 * u, 8 * u);
                path.lineTo(31 * u, 13 * u);
                path.lineTo(31 * u, 36 * u);
                path.lineTo(14 * u, 36 * u);
                path.close();
                c.drawPath(path, p);
            }
        } else {
            String e2 = ext(e.file);
            int col = colorFor(e2);
            p.setColor(col);
            c.drawRoundRect(new RectF(7 * u, 4 * u, 37 * u, 40 * u), 4 * u, 4 * u, p);
            String label = e2.isEmpty() ? "" : e2.toUpperCase(Locale.ROOT);
            if (label.length() > 4) label = label.substring(0, 4);
            p.setColor(Color.WHITE);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(label.length() <= 3 ? 10 * u : 8.5f * u);
            c.drawText(label, 22 * u, 27 * u, p);
        }
        icons.put(key, b);
        return b;
    }

    // ------------------------------------------------------------------ navigation

    private List<File[]> volumes() {
        // [root] entries; index 0 is internal storage
        List<File[]> out = new ArrayList<>();
        File primary = Environment.getExternalStorageDirectory();
        out.add(new File[]{primary});
        File[] dirs = getExternalFilesDirs(null);
        if (dirs != null) {
            for (int i = 1; i < dirs.length; i++) {
                if (dirs[i] == null) continue;
                String p = dirs[i].getAbsolutePath();
                int idx = p.indexOf("/Android/data");
                if (idx > 0) out.add(new File[]{new File(p.substring(0, idx))});
            }
        }
        return out;
    }

    private void showHome() {
        current = null;
        selected.clear();
        if (searching) closeSearch(); // closeSearch renders home
        else renderHome();
    }

    private void renderHome() {
        loadGen++;
        list.setVisibility(View.VISIBLE);
        permissionView.setVisibility(View.GONE);
        List<Entry> out = new ArrayList<>();
        List<File[]> vols = volumes();
        for (int i = 0; i < vols.size(); i++) {
            File root = vols.get(i)[0];
            Entry e = new Entry();
            e.file = root;
            e.kind = KIND_VOLUME;
            e.dir = true;
            e.sd = i > 0;
            e.title = i == 0 ? "Внутренняя память" : (vols.size() > 2 ? "SD-карта " + i : "SD-карта");
            try {
                StatFs st = new StatFs(root.getAbsolutePath());
                long total = st.getTotalBytes(), free = st.getAvailableBytes();
                e.sub = "Свободно " + size(free) + " из " + size(total);
            } catch (Exception ex) {
                e.sub = root.getAbsolutePath();
            }
            out.add(e);
        }
        String[][] quick = {
                {Environment.DIRECTORY_DOWNLOADS, "Загрузки"},
                {Environment.DIRECTORY_DCIM, "Камера"},
                {Environment.DIRECTORY_PICTURES, "Изображения"},
                {Environment.DIRECTORY_MOVIES, "Видео"},
                {Environment.DIRECTORY_MUSIC, "Музыка"},
                {Environment.DIRECTORY_DOCUMENTS, "Документы"}};
        for (String[] q : quick) {
            File f = Environment.getExternalStoragePublicDirectory(q[0]);
            if (f == null || !f.isDirectory()) continue;
            Entry e = new Entry();
            e.file = f;
            e.kind = KIND_SHORTCUT;
            e.dir = true;
            e.title = q[1];
            e.sub = f.getAbsolutePath();
            out.add(e);
        }
        setEntries(out);
        titleView.setText("Файлы");
        pathView.setText("");
        updateBars();
    }

    private boolean isVolumeRoot(File f) {
        for (File[] v : volumes()) if (v[0].getAbsolutePath().equals(f.getAbsolutePath())) return true;
        return false;
    }

    private void goUp() {
        if (current == null) return;
        if (isVolumeRoot(current)) {
            showHome();
            return;
        }
        File parent = current.getParentFile();
        if (parent == null || !parent.canRead()) showHome();
        else openDir(parent);
    }

    private void openDir(File dir) {
        current = dir;
        selected.clear();
        if (searching) closeSearch();
        list.setVisibility(View.VISIBLE);
        permissionView.setVisibility(View.GONE);
        titleView.setText(displayName(dir));
        pathView.setText(dir.getAbsolutePath());
        loadDir(dir, true);
    }

    private String displayName(File dir) {
        List<File[]> vols = volumes();
        for (int i = 0; i < vols.size(); i++) {
            if (vols.get(i)[0].getAbsolutePath().equals(dir.getAbsolutePath()))
                return i == 0 ? "Внутренняя память" : "SD-карта";
        }
        return dir.getName();
    }

    private void reload() {
        if (current == null) showHome();
        else if (!current.isDirectory()) goUp();
        else loadDir(current, false);
    }

    private void loadDir(File dir, boolean scrollTop) {
        final int gen = ++loadGen;
        io.execute(() -> {
            File[] fs = dir.listFiles();
            List<Entry> out = new ArrayList<>();
            if (fs != null) {
                for (File f : fs) {
                    if (!showHidden && f.getName().startsWith(".")) continue;
                    out.add(itemEntry(f, null));
                }
            }
            sort(out);
            ui.post(() -> {
                if (gen != loadGen || current == null || !current.equals(dir)) return;
                setEntries(out);
                if (scrollTop) list.setSelection(0);
                emptyView.setText(fs == null ? "Нет доступа к этой папке" : "Папка пуста");
            });
        });
    }

    private Entry itemEntry(File f, String where) {
        Entry e = new Entry();
        e.file = f;
        e.kind = KIND_ITEM;
        e.dir = f.isDirectory();
        e.title = f.getName();
        e.modified = f.lastModified();
        String date = dateFmt.format(new Date(e.modified));
        if (e.dir) {
            String[] kids = f.list();
            int n = kids == null ? 0 : kids.length;
            e.sub = count(n) + " · " + date;
        } else {
            e.size = f.length();
            e.sub = size(e.size) + " · " + date;
        }
        if (where != null) e.sub = where + " · " + e.sub;
        return e;
    }

    private void sort(List<Entry> l) {
        Comparator<Entry> c;
        if (sortMode == 1) c = (a, b) -> Long.compare(a.modified, b.modified);
        else if (sortMode == 2) c = (a, b) -> Long.compare(a.size, b.size);
        else c = (a, b) -> a.title.compareToIgnoreCase(b.title);
        final Comparator<Entry> base = sortDesc ? c.reversed() : c;
        Collections.sort(l, (a, b) -> {
            if (a.dir != b.dir) return a.dir ? -1 : 1;
            return base.compare(a, b);
        });
    }

    private void setEntries(List<Entry> l) {
        entries.clear();
        entries.addAll(l);
        adapter.notifyDataSetChanged();
        emptyView.setVisibility(l.isEmpty() && permissionView.getVisibility() != View.VISIBLE ? View.VISIBLE : View.GONE);
    }

    private void onRowClick(Entry e) {
        if (!selected.isEmpty() && e.kind == KIND_ITEM) {
            toggle(e.file);
            return;
        }
        if (e.dir) openDir(e.file);
        else openFile(e.file);
    }

    private boolean onRowLongClick(Entry e) {
        if (e.kind != KIND_ITEM) return false;
        toggle(e.file);
        return true;
    }

    private void toggle(File f) {
        if (!selected.remove(f)) selected.add(f);
        adapter.notifyDataSetChanged();
        updateBars();
    }

    private void clearSelection() {
        selected.clear();
        adapter.notifyDataSetChanged();
        updateBars();
    }

    private void updateBars() {
        boolean sel = !selected.isEmpty();
        selectionBar.setVisibility(sel ? View.VISIBLE : View.GONE);
        pasteBar.setVisibility(!sel && !clip.isEmpty() ? View.VISIBLE : View.GONE);
        if (!clip.isEmpty()) pasteInfo.setText((clipCut ? "Переместить: " : "Копировать: ") + count(clip.size()));
        normalTools.setVisibility(sel ? View.GONE : View.VISIBLE);
        backBtn.setVisibility(sel || searching || current != null ? View.VISIBLE : View.GONE);
        if (sel) {
            titleView.setText("Выбрано: " + selected.size());
        } else if (current == null) {
            titleView.setText("Файлы");
        } else {
            titleView.setText(displayName(current));
        }
    }

    // ------------------------------------------------------------------ search

    private void openSearch() {
        searching = true;
        searchField.setVisibility(View.VISIBLE);
        searchField.setText("");
        searchField.requestFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(searchField, InputMethodManager.SHOW_IMPLICIT);
        updateBars();
    }

    private void closeSearch() {
        searching = false;
        searchGen++;
        searchField.setVisibility(View.GONE);
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(searchField.getWindowToken(), 0);
        updateBars();
        if (current == null) renderHome();
        else loadDir(current, true);
    }

    private void runSearch(String q) {
        if (!searching) return;
        final int gen = ++searchGen;
        if (q.isEmpty()) {
            if (current == null) renderHome();
            else loadDir(current, true);
            return;
        }
        loadGen++; // drop any folder listing still on its way
        final File base = current != null ? current : Environment.getExternalStorageDirectory();
        final String needle = q.toLowerCase(Locale.ROOT);
        emptyView.setText("Ищу…");
        setEntries(new ArrayList<>());
        searchIo.execute(() -> {
            List<Entry> found = new ArrayList<>();
            searchIn(base, base, needle, found, gen, 0);
            if (gen != searchGen) return;
            sort(found);
            ui.post(() -> {
                if (gen != searchGen) return;
                setEntries(found);
                emptyView.setText("Ничего не найдено");
            });
        });
    }

    private void searchIn(File base, File dir, String needle, List<Entry> out, int gen, int depth) {
        if (gen != searchGen || out.size() >= 300 || depth > 14) return;
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (gen != searchGen || out.size() >= 300) return;
            if (!showHidden && f.getName().startsWith(".")) continue;
            if (f.getName().toLowerCase(Locale.ROOT).contains(needle)) {
                String rel = f.getParentFile() == null ? "" : f.getParentFile().getAbsolutePath()
                        .substring(Math.min(base.getAbsolutePath().length(), f.getParentFile().getAbsolutePath().length()));
                out.add(itemEntry(f, rel.isEmpty() ? "/" : rel));
            }
            if (f.isDirectory()) searchIn(base, f, needle, out, gen, depth + 1);
        }
    }

    // ------------------------------------------------------------------ menus

    private void showSortMenu(View anchor) {
        PopupMenu m = new PopupMenu(this, anchor);
        Menu menu = m.getMenu();
        String[] names = {"По имени", "По дате", "По размеру"};
        for (int i = 0; i < names.length; i++) {
            MenuItem it = menu.add(0, i, i, names[i]);
            it.setCheckable(true);
            it.setChecked(sortMode == i);
        }
        MenuItem desc = menu.add(0, 10, 10, "Обратный порядок");
        desc.setCheckable(true);
        desc.setChecked(sortDesc);
        m.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 10) sortDesc = !sortDesc;
            else sortMode = item.getItemId();
            prefs.edit().putInt("sort", sortMode).putBoolean("desc", sortDesc).apply();
            if (searching) {
                List<Entry> copy = new ArrayList<>(entries);
                sort(copy);
                setEntries(copy);
            } else {
                reload();
            }
            return true;
        });
        m.show();
    }

    private void showMoreMenu(View anchor) {
        PopupMenu m = new PopupMenu(this, anchor);
        Menu menu = m.getMenu();
        if (current != null) menu.add(0, 1, 1, "Новая папка");
        MenuItem hidden = menu.add(0, 2, 2, "Показывать скрытые");
        hidden.setCheckable(true);
        hidden.setChecked(showHidden);
        menu.add(0, 3, 3, "Обновить");
        if (current != null) menu.add(0, 4, 4, "Домой");
        m.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1: newFolder(); break;
                case 2:
                    showHidden = !showHidden;
                    prefs.edit().putBoolean("hidden", showHidden).apply();
                    reload();
                    break;
                case 3: reload(); break;
                case 4: showHome(); break;
                default: break;
            }
            return true;
        });
        m.show();
    }

    private void showSelectionMenu(View anchor) {
        PopupMenu m = new PopupMenu(this, anchor);
        Menu menu = m.getMenu();
        List<File> sel = new ArrayList<>(selected);
        boolean one = sel.size() == 1;
        boolean allFiles = true;
        for (File f : sel) if (f.isDirectory()) allFiles = false;
        if (one) menu.add(0, 1, 1, "Переименовать");
        if (allFiles) menu.add(0, 2, 2, "Поделиться");
        if (one && !sel.get(0).isDirectory()) menu.add(0, 3, 3, "Открыть с помощью…");
        menu.add(0, 4, 4, "Сжать в ZIP");
        if (one && ext(sel.get(0)).equals("zip")) menu.add(0, 5, 5, "Распаковать");
        menu.add(0, 6, 6, "Свойства");
        menu.add(0, 7, 7, "Выбрать всё");
        m.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1: rename(sel.get(0)); break;
                case 2: share(sel); break;
                case 3: openWith(sel.get(0)); break;
                case 4: compress(sel); break;
                case 5: extract(sel.get(0)); break;
                case 6: properties(sel); break;
                case 7:
                    for (Entry e : entries) if (e.kind == KIND_ITEM) selected.add(e.file);
                    adapter.notifyDataSetChanged();
                    updateBars();
                    break;
                default: break;
            }
            return true;
        });
        m.show();
    }

    // ------------------------------------------------------------------ dialogs

    private EditText dialogInput(String value) {
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setText(value);
        e.setTextColor(ink);
        return e;
    }

    private View padded(View v) {
        LinearLayout l = col();
        l.setPadding(dp(20), dp(8), dp(20), 0);
        l.addView(v, matchWrap());
        return l;
    }

    private static boolean badName(String n) {
        return n.isEmpty() || n.contains("/") || n.equals(".") || n.equals("..");
    }

    private void newFolder() {
        if (current == null) return;
        EditText in = dialogInput("Новая папка");
        new AlertDialog.Builder(this)
                .setTitle("Новая папка")
                .setView(padded(in))
                .setPositiveButton("Создать", (d, w) -> {
                    String n = in.getText().toString().trim();
                    if (badName(n)) {
                        toast("Недопустимое имя");
                        return;
                    }
                    File f = new File(current, n);
                    if (f.exists()) toast("Такое имя уже есть");
                    else if (!f.mkdirs()) toast("Не удалось создать папку");
                    reload();
                })
                .setNegativeButton("Отмена", null)
                .show();
        in.selectAll();
        in.requestFocus();
    }

    private void rename(File f) {
        EditText in = dialogInput(f.getName());
        new AlertDialog.Builder(this)
                .setTitle("Переименовать")
                .setView(padded(in))
                .setPositiveButton("Готово", (d, w) -> {
                    String n = in.getText().toString().trim();
                    if (badName(n)) {
                        toast("Недопустимое имя");
                        return;
                    }
                    File to = new File(f.getParentFile(), n);
                    if (to.exists()) toast("Такое имя уже есть");
                    else if (!f.renameTo(to)) toast("Не удалось переименовать");
                    clearSelection();
                    reload();
                })
                .setNegativeButton("Отмена", null)
                .show();
        int dot = f.getName().lastIndexOf('.');
        if (dot > 0 && !f.isDirectory()) in.setSelection(0, dot);
        else in.selectAll();
        in.requestFocus();
    }

    private void confirmDelete() {
        final List<File> sel = new ArrayList<>(selected);
        String what = sel.size() == 1 ? "«" + sel.get(0).getName() + "»" : count(sel.size());
        new AlertDialog.Builder(this)
                .setTitle("Удалить " + what + "?")
                .setMessage("Файлы удаляются без корзины, восстановить их будет нельзя.")
                .setPositiveButton("Удалить", (d, w) -> {
                    clearSelection();
                    runOp("Удаляю…", () -> {
                        int failed = 0;
                        for (File f : sel) if (!deleteRecursive(f)) failed++;
                        return failed == 0 ? "Удалено" : "Не удалось удалить: " + failed;
                    });
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void properties(List<File> sel) {
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(sel.size() == 1 ? sel.get(0).getName() : "Выбрано: " + sel.size())
                .setMessage("Считаю…")
                .setPositiveButton("Закрыть", null)
                .show();
        io.execute(() -> {
            long[] acc = new long[3]; // bytes, files, folders
            for (File f : sel) measure(f, acc);
            StringBuilder sb = new StringBuilder();
            if (sel.size() == 1) {
                File f = sel.get(0);
                sb.append("Путь: ").append(f.getAbsolutePath()).append("\n\n");
                sb.append("Тип: ").append(f.isDirectory() ? "папка" : FileProvider.mimeOf(f)).append("\n");
                sb.append("Изменён: ").append(dateFmt.format(new Date(f.lastModified()))).append("\n");
            }
            sb.append("Размер: ").append(size(acc[0])).append(" (").append(String.format(Locale.US, "%,d", acc[0]).replace(',', ' ')).append(" байт)\n");
            if (acc[2] > 0 || sel.size() > 1) sb.append("Содержит: файлов ").append(acc[1]).append(", папок ").append(acc[2]);
            final String msg = sb.toString();
            ui.post(() -> {
                if (dlg.isShowing()) dlg.setMessage(msg);
            });
        });
    }

    private void measure(File f, long[] acc) {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) {
                if (k.isDirectory()) acc[2]++;
                measure(k, acc);
            }
        } else {
            acc[0] += f.length();
            acc[1]++;
        }
    }

    // ------------------------------------------------------------------ open / share

    private void openFile(File f) {
        Intent i = new Intent(Intent.ACTION_VIEW);
        Uri u = FileProvider.uriFor(f);
        i.setDataAndType(u, FileProvider.mimeOf(f));
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        try {
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            openWith(f);
        }
    }

    private void openWith(File f) {
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(FileProvider.uriFor(f), "*/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(i, "Открыть с помощью"));
        } catch (Exception e) {
            toast("Нет приложения, чтобы открыть этот файл");
        }
    }

    private void share(List<File> files) {
        ArrayList<Uri> uris = new ArrayList<>();
        for (File f : files) uris.add(FileProvider.uriFor(f));
        Intent i;
        if (uris.size() == 1) {
            i = new Intent(Intent.ACTION_SEND);
            i.setType(FileProvider.mimeOf(files.get(0)));
            i.putExtra(Intent.EXTRA_STREAM, uris.get(0));
        } else {
            i = new Intent(Intent.ACTION_SEND_MULTIPLE);
            i.setType("*/*");
            i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        }
        ClipData cd = ClipData.newRawUri("", uris.get(0));
        for (int k = 1; k < uris.size(); k++) cd.addItem(new ClipData.Item(uris.get(k)));
        i.setClipData(cd);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(i, "Поделиться"));
        } catch (Exception e) {
            toast("Не удалось поделиться");
        }
    }

    // ------------------------------------------------------------------ copy / move / delete

    private void toClipboard(boolean cut) {
        clip = new ArrayList<>(selected);
        clipCut = cut;
        clearSelection();
        toast(cut ? "Откройте папку и нажмите «Вставить»" : "Скопировано. Откройте папку и нажмите «Вставить»");
    }

    private void paste() {
        if (current == null) {
            toast("Откройте папку, куда вставить");
            return;
        }
        final File target = current;
        final List<File> items = new ArrayList<>(clip);
        final boolean cut = clipCut;
        for (File f : items) {
            if (f.isDirectory() && isInside(target, f)) {
                toast("Нельзя вставить папку саму в себя");
                return;
            }
        }
        clip = new ArrayList<>();
        updateBars();
        runOp(cut ? "Перемещаю…" : "Копирую…", () -> {
            int failed = 0;
            for (File src : items) {
                if (!src.exists()) {
                    failed++;
                    continue;
                }
                if (cut && target.equals(src.getParentFile())) continue;
                File dst = unique(target, src.getName());
                try {
                    if (cut) {
                        if (!src.renameTo(dst)) {
                            copyRecursive(src, dst);
                            if (!deleteRecursive(src)) failed++;
                        }
                    } else {
                        copyRecursive(src, dst);
                    }
                } catch (IOException e) {
                    failed++;
                }
            }
            String done = cut ? "Перемещено" : "Скопировано";
            return failed == 0 ? done : done + ", ошибок: " + failed;
        });
    }

    private interface Op {
        String run() throws Exception;
    }

    private void runOp(String progress, Op op) {
        busy = true;
        pathView.setText(progress);
        io.execute(() -> {
            String msg;
            try {
                msg = op.run();
            } catch (Exception e) {
                msg = "Ошибка: " + e.getMessage();
            }
            final String m = msg;
            ui.post(() -> {
                busy = false;
                if (current != null) pathView.setText(current.getAbsolutePath());
                toast(m);
                reload();
            });
        });
    }

    private static boolean isInside(File child, File parent) {
        String c = child.getAbsolutePath() + "/";
        String p = parent.getAbsolutePath() + "/";
        return c.startsWith(p);
    }

    private static File unique(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        String base = name, ext = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            base = name.substring(0, dot);
            ext = name.substring(dot);
        }
        for (int i = 1; ; i++) {
            f = new File(dir, base + " (" + i + ")" + ext);
            if (!f.exists()) return f;
        }
    }

    private static void copyRecursive(File src, File dst) throws IOException {
        if (src.isDirectory()) {
            if (!dst.mkdirs() && !dst.isDirectory()) throw new IOException("mkdir");
            File[] kids = src.listFiles();
            if (kids != null) for (File k : kids) copyRecursive(k, new File(dst, k.getName()));
        } else {
            try (InputStream in = new BufferedInputStream(new FileInputStream(src));
                 OutputStream out = new BufferedOutputStream(new FileOutputStream(dst))) {
                copy(in, out);
            }
            //noinspection ResultOfMethodCallIgnored
            dst.setLastModified(src.lastModified());
        }
    }

    private static boolean deleteRecursive(File f) {
        File[] kids = f.isDirectory() ? f.listFiles() : null;
        if (kids != null) for (File k : kids) deleteRecursive(k);
        return f.delete() || !f.exists();
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }

    // ------------------------------------------------------------------ zip

    private void compress(List<File> sel) {
        clearSelection();
        final File dir = sel.get(0).getParentFile();
        if (dir == null) return;
        final String name = sel.size() == 1 ? sel.get(0).getName().replaceAll("\\.[^.]*$", "") + ".zip" : "Архив.zip";
        runOp("Сжимаю…", () -> {
            File out = unique(dir, name);
            try (ZipOutputStream z = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(out)))) {
                for (File f : sel) addToZip(z, f, f.getName());
            }
            return "Создан " + out.getName();
        });
    }

    private static void addToZip(ZipOutputStream z, File f, String path) throws IOException {
        if (f.isDirectory()) {
            z.putNextEntry(new ZipEntry(path + "/"));
            z.closeEntry();
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) addToZip(z, k, path + "/" + k.getName());
        } else {
            ZipEntry e = new ZipEntry(path);
            e.setTime(f.lastModified());
            z.putNextEntry(e);
            try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
                copy(in, z);
            }
            z.closeEntry();
        }
    }

    private void extract(File zip) {
        clearSelection();
        final File dir = zip.getParentFile();
        if (dir == null) return;
        runOp("Распаковываю…", () -> {
            File target = unique(dir, zip.getName().replaceAll("\\.zip$", ""));
            if (!target.mkdirs()) throw new IOException("Не удалось создать папку");
            String base = target.getCanonicalPath() + File.separator;
            try (ZipInputStream zin = new ZipInputStream(new BufferedInputStream(new FileInputStream(zip)))) {
                ZipEntry e;
                while ((e = zin.getNextEntry()) != null) {
                    File f = new File(target, e.getName());
                    if (!f.getCanonicalPath().startsWith(base)) continue;
                    if (e.isDirectory()) {
                        //noinspection ResultOfMethodCallIgnored
                        f.mkdirs();
                        continue;
                    }
                    File parent = f.getParentFile();
                    if (parent != null) //noinspection ResultOfMethodCallIgnored
                        parent.mkdirs();
                    try (OutputStream out = new BufferedOutputStream(new FileOutputStream(f))) {
                        copy(zin, out);
                    }
                }
            }
            return "Распаковано в «" + target.getName() + "»";
        });
    }

    // ------------------------------------------------------------------ formatting

    static String size(long b) {
        if (b < 1024) return b + " Б";
        String[] u = {"КБ", "МБ", "ГБ", "ТБ"};
        double v = b;
        int i = -1;
        do {
            v /= 1024;
            i++;
        } while (v >= 1024 && i < u.length - 1);
        String num = v < 10 ? String.format(Locale.US, "%.1f", v).replace('.', ',') : String.valueOf(Math.round(v));
        return num + " " + u[i];
    }

    static String count(int n) {
        int m10 = n % 10, m100 = n % 100;
        String w = (m10 == 1 && m100 != 11) ? "объект" : (m10 >= 2 && m10 <= 4 && (m100 < 10 || m100 >= 20)) ? "объекта" : "объектов";
        return n + " " + w;
    }

    // ------------------------------------------------------------------ list adapter

    private static final class Holder {
        ImageView icon;
        TextView title, sub;
        String thumbKey;
    }

    private final class Adapter extends BaseAdapter {
        @Override
        public int getCount() {
            return entries.size();
        }

        @Override
        public Object getItem(int position) {
            return entries.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Holder h;
            View v = convertView;
            if (v == null) {
                LinearLayout r = row();
                r.setGravity(Gravity.CENTER_VERTICAL);
                r.setPadding(dp(16), dp(10), dp(16), dp(10));
                h = new Holder();
                h.icon = new ImageView(MainActivity.this);
                h.icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
                r.addView(h.icon, new LinearLayout.LayoutParams(dp(44), dp(44)));
                LinearLayout texts = col();
                texts.setPadding(dp(14), 0, 0, 0);
                h.title = text("", 16, ink, false);
                h.title.setSingleLine(true);
                h.title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                h.sub = text("", 13, muted, false);
                h.sub.setSingleLine(true);
                h.sub.setEllipsize(TextUtils.TruncateAt.END);
                texts.addView(h.title);
                texts.addView(h.sub);
                r.addView(texts, weight());
                r.setTag(h);
                v = r;
            } else {
                h = (Holder) v.getTag();
            }
            Entry e = entries.get(position);
            h.title.setText(e.title);
            h.sub.setText(e.sub);
            h.title.setTypeface(e.kind == KIND_ITEM ? Typeface.DEFAULT : Typeface.DEFAULT_BOLD);
            v.setBackgroundColor(selected.contains(e.file) ? accentSoft : Color.TRANSPARENT);

            h.thumbKey = null;
            if (e.kind == KIND_ITEM && !e.dir && isImage(ext(e.file))) {
                String key = e.file.getAbsolutePath() + ":" + e.modified;
                h.thumbKey = key;
                Bitmap t = thumbs.get(key);
                if (t != null) {
                    h.icon.setImageBitmap(t);
                } else {
                    h.icon.setImageBitmap(iconFor(e));
                    loadThumb(e.file, key, h);
                }
            } else {
                h.icon.setImageBitmap(iconFor(e));
            }
            return v;
        }
    }

    private void loadThumb(File f, String key, Holder h) {
        final int target = dp(44);
        thumbIo.execute(() -> {
            try {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(f.getAbsolutePath(), o);
                int sample = 1;
                while (o.outWidth / (sample * 2) >= target && o.outHeight / (sample * 2) >= target) sample *= 2;
                BitmapFactory.Options o2 = new BitmapFactory.Options();
                o2.inSampleSize = sample;
                Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath(), o2);
                if (b == null) return;
                int m = Math.min(b.getWidth(), b.getHeight());
                Bitmap sq = Bitmap.createBitmap(b, (b.getWidth() - m) / 2, (b.getHeight() - m) / 2, m, m);
                Bitmap small = Bitmap.createScaledBitmap(sq, target, target, true);
                Bitmap rounded = Bitmap.createBitmap(target, target, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(rounded);
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                c.drawRoundRect(new RectF(0, 0, target, target), dp(8), dp(8), p);
                p.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_IN));
                c.drawBitmap(small, 0, 0, p);
                thumbs.put(key, rounded);
                ui.post(() -> {
                    if (key.equals(h.thumbKey)) h.icon.setImageBitmap(rounded);
                });
            } catch (Throwable ignored) {
            }
        });
    }
}
