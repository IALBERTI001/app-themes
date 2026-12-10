package com.drakkar.termreader;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.util.Xml;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Terminal Reader: a green phosphor PDF / DOCX reader.
 * Tabs: LIBRARY (list + detail), READ (the open file), SYS (device status).
 * Bottom status bar: battery, memory, position, clock.
 */
public class MainActivity extends Activity {

    // ---- colors (retro terminal palette) ----
    static final int BG = Color.parseColor("#071207");
    static final int PH = Color.parseColor("#33ff66");
    static final int DIM = Color.parseColor("#1f9940");
    static final int BAR = Color.parseColor("#0e2a12");
    static final int AMBER = Color.parseColor("#ffb000");
    static final int RED = Color.parseColor("#ff4040");

    static final int REQ_PICK = 7;

    Typeface font;
    SharedPreferences prefs;
    final Handler ui = new Handler(Looper.getMainLooper());

    // layout parts
    TextView[] tabs = new TextView[3];
    TextView mode;
    FrameLayout body;
    TextView segBattery, segMem, segPos, segClock;
    int activeTab = 0;

    // library
    final List<Doc> allDocs = new ArrayList<>();
    final List<Doc> shown = new ArrayList<>();
    int filter = 0; // 0 all, 1 pdf, 2 docx
    int selected = 0;
    ListView list;
    DocAdapter adapter;
    TextView detail;
    TextView[] subTabs = new TextView[3];
    View libraryView, readView, sysView;

    // reader
    Doc openDoc;
    PdfRenderer pdf;
    ParcelFileDescriptor pfd;
    int page = 0;
    ScrollView readScroll;
    ImageView pageImage;
    TextView docText;
    Bitmap pageBmp;
    TextView sysText;

    static class Doc {
        String name, type; File file; long size;
    }

    // =====================================================================
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        prefs = getSharedPreferences("reader", MODE_PRIVATE);
        try { font = Typeface.createFromAsset(getAssets(), "vt323.ttf"); }
        catch (Exception e) { font = Typeface.MONOSPACE; }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(12), dp(10), dp(12), dp(8));

        // ---- top tab bar ----
        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setGravity(Gravity.CENTER_VERTICAL);
        String[] names = {"LIBRARY", "READ", "SYS"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView t = label(names[i], 34, DIM);
            t.setTypeface(font, Typeface.BOLD);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(14), dp(2), dp(14), dp(2));
            t.setOnClickListener(v -> showTab(idx));
            tabBar.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
            tabs[i] = t;
        }
        root.addView(tabBar);
        View rule = new View(this);
        rule.setBackgroundColor(PH);
        root.addView(rule, new LinearLayout.LayoutParams(-1, dp(2)));

        mode = label("OFFLINE", 20, DIM);
        mode.setGravity(Gravity.CENTER);
        mode.setPadding(0, dp(4), 0, dp(4));
        root.addView(mode);

        body = new FrameLayout(this);
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1f));

        // ---- bottom status bar ----
        LinearLayout status = new LinearLayout(this);
        status.setPadding(0, dp(6), 0, 0);
        segBattery = seg(status); segMem = seg(status); segPos = seg(status); segClock = seg(status);
        root.addView(status);

        setContentView(root);

        libraryView = buildLibrary();
        readView = buildReader();
        sysView = buildSys();
        body.addView(libraryView);
        body.addView(readView);
        body.addView(sysView);

        showTab(0);
        tick();
        scanAsync();

        if (!handleViewIntent(getIntent())) {
            String last = prefs.getString("last", null);
            if (last != null) for (Doc d : allDocs) if (d.name.equals(last)) { open(d, false); break; }
        }
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        handleViewIntent(i);
    }

    boolean handleViewIntent(Intent i) {
        if (i != null && Intent.ACTION_VIEW.equals(i.getAction()) && i.getData() != null) {
            final Uri u = i.getData();
            mode.setText("IMPORTING...");
            new Thread(() -> {
                try {
                    copyIn(u);
                    ui.post(() -> {
                        scanAsync();
                        String src = u.toString();
                        for (Doc d : allDocs) if (src.equals(prefs.getString("src_" + d.name, ""))) { open(d, true); break; }
                    });
                } catch (Exception e) { ui.post(() -> fail("COULD NOT IMPORT FILE")); }
            }).start();
            return true;
        }
        return false;
    }

    @Override
    public void onBackPressed() {
        // Works as a home screen too, so Back never leaves the app.
        if (activeTab != 0) showTab(0);
    }

    @Override
    protected void onDestroy() {
        closePdf();
        super.onDestroy();
    }

    // =====================================================================
    // small view helpers
    int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    TextView label(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(font);
        return t;
    }

    TextView seg(LinearLayout parent) {
        TextView t = label("", 20, PH);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setPadding(dp(6), dp(4), dp(6), dp(4));
        GradientDrawable g = new GradientDrawable();
        g.setColor(BAR);
        g.setStroke(dp(1), PH);
        t.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        parent.addView(t, lp);
        return t;
    }

    TextView button(String s, View.OnClickListener l) {
        TextView t = label(s, 24, PH);
        t.setTypeface(font, Typeface.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(14), dp(8), dp(14), dp(8));
        GradientDrawable g = new GradientDrawable();
        g.setColor(BG);
        g.setStroke(dp(2), PH);
        t.setBackground(g);
        t.setOnClickListener(l);
        return t;
    }

    void boxed(TextView t, boolean on) {
        if (on) {
            GradientDrawable g = new GradientDrawable();
            g.setColor(BG);
            g.setStroke(dp(2), PH);
            t.setBackground(g);
            t.setTextColor(PH);
        } else {
            t.setBackground(null);
            t.setTextColor(DIM);
        }
    }

    // =====================================================================
    // tabs
    void showTab(int i) {
        activeTab = i;
        for (int k = 0; k < 3; k++) boxed(tabs[k], k == i);
        libraryView.setVisibility(i == 0 ? View.VISIBLE : View.GONE);
        readView.setVisibility(i == 1 ? View.VISIBLE : View.GONE);
        sysView.setVisibility(i == 2 ? View.VISIBLE : View.GONE);
        if (i == 0) mode.setText(allDocs.isEmpty() ? "NO FOLDER LINKED" : "LIBRARY // " + allDocs.size() + " FILES");
        if (i == 1) mode.setText(openDoc == null ? "NO FILE OPEN" : "READING // " + openDoc.name.toUpperCase(Locale.US));
        if (i == 2) { mode.setText("SYSTEM STATUS"); refreshSys(); }
        updatePos();
    }

    // =====================================================================
    // LIBRARY tab: sub-tabs, list on the left, detail on the right
    View buildLibrary() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);

        LinearLayout subs = new LinearLayout(this);
        subs.setGravity(Gravity.CENTER);
        String[] sn = {"ALL", "PDF", "DOCX"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView t = label(sn[i], 24, DIM);
            t.setPadding(dp(18), dp(2), dp(18), dp(2));
            t.setOnClickListener(x -> { filter = idx; applyFilter(); });
            subs.addView(t);
            subTabs[i] = t;
        }
        v.addView(subs);

        LinearLayout split = new LinearLayout(this);
        split.setPadding(0, dp(6), 0, dp(6));

        list = new ListView(this);
        list.setDivider(null);
        list.setBackgroundColor(BG);
        list.setSelector(android.R.color.transparent);
        adapter = new DocAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, view, pos, id) -> {
            if (pos == selected) open(shown.get(pos), true);
            else { selected = pos; adapter.notifyDataSetChanged(); showDetail(); }
        });
        split.addView(list, new LinearLayout.LayoutParams(0, -1, 1.1f));

        View sep = new View(this);
        sep.setBackgroundColor(DIM);
        split.addView(sep, new LinearLayout.LayoutParams(dp(2), -1));

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(dp(14), 0, 0, 0);
        detail = label("", 22, PH);
        ScrollView ds = new ScrollView(this);
        ds.addView(detail);
        right.addView(ds, new LinearLayout.LayoutParams(-1, 0, 1f));
        right.addView(button("[ OPEN ]", x -> { if (!shown.isEmpty()) open(shown.get(selected), true); }),
                new LinearLayout.LayoutParams(-1, -2));
        split.addView(right, new LinearLayout.LayoutParams(0, -1, 1f));
        v.addView(split, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout actions = new LinearLayout(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        actions.addView(button("+ ADD FROM DRIVE", x -> pickFromDrive()), lp);
        actions.addView(button("SYNC", x -> syncAll()), lp);
        actions.addView(button("REMOVE", x -> removeSelected()), lp);
        v.addView(actions);

        applyFilter();
        return v;
    }

    class DocAdapter extends BaseAdapter {
        public int getCount() { return shown.size(); }
        public Object getItem(int p) { return shown.get(p); }
        public long getItemId(int p) { return p; }
        public View getView(int p, View cv, ViewGroup parent) {
            TextView t = cv instanceof TextView ? (TextView) cv : label("", 24, PH);
            t.setSingleLine(true);
            t.setPadding(dp(10), dp(8), dp(10), dp(8));
            Doc d = shown.get(p);
            t.setText((d.type.equals("pdf") ? "[PDF] " : "[DOC] ") + d.name);
            boolean sel = p == selected;
            t.setBackgroundColor(sel ? PH : BG);
            t.setTextColor(sel ? BG : PH);
            t.setTypeface(font, sel ? Typeface.BOLD : Typeface.NORMAL);
            return t;
        }
    }

    void applyFilter() {
        shown.clear();
        for (Doc d : allDocs) {
            if (filter == 0 || (filter == 1 && d.type.equals("pdf")) || (filter == 2 && d.type.equals("docx")))
                shown.add(d);
        }
        for (int i = 0; i < 3; i++) subTabs[i].setTextColor(i == filter ? PH : DIM);
        if (selected >= shown.size()) selected = 0;
        if (adapter != null) adapter.notifyDataSetChanged();
        showDetail();
    }

    void showDetail() {
        if (shown.isEmpty()) {
            detail.setText("LIBRARY EMPTY.\n\nTap + ADD FROM DRIVE, then pick Google Drive in the menu and choose your files (PDF, Word or Google Docs).\n\nFiles are saved on the tablet, so they open fast and work offline.\n\nTap SYNC later to pull new edits.");
            return;
        }
        Doc d = shown.get(selected);
        String pos = prefs.getString("pos_" + d.name, null);
        StringBuilder s = new StringBuilder();
        s.append(d.name.toUpperCase(Locale.US)).append("\n\n");
        s.append("TYPE      ").append(d.type.toUpperCase(Locale.US)).append('\n');
        s.append("SIZE      ").append(human(d.size)).append('\n');
        s.append("PROGRESS  ").append(pos == null ? "NEW" : pos).append('\n');
        s.append("\nTap the row again or OPEN to read.");
        detail.setText(s);
    }

    static String human(long b) {
        if (b <= 0) return "?";
        if (b < 1024 * 1024) return (b / 1024) + " KB";
        return String.format(Locale.US, "%.1f MB", b / 1048576.0);
    }

    // ---- library = local copies of files added from Google Drive (or any picker source) ----
    static final String GDOC = "application/vnd.google-apps.document";
    static final String DOCX_MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    File libDir() {
        File d = new File(getFilesDir(), "library");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    void pickFromDrive() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/pdf", DOCX_MIME, GDOC});
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { startActivityForResult(i, REQ_PICK); }
        catch (Exception e) { fail("FILE PICKER NOT AVAILABLE"); }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_PICK || res != RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int k = 0; k < data.getClipData().getItemCount(); k++) uris.add(data.getClipData().getItemAt(k).getUri());
        } else if (data.getData() != null) uris.add(data.getData());
        for (Uri u : uris) {
            try { getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch (Exception ignored) { }
        }
        importAsync(uris);
    }

    /** Copies each picked file into the app (Google Docs are exported as DOCX), so reading works offline. */
    void importAsync(List<Uri> uris) {
        if (uris.isEmpty()) { scanAsync(); return; }
        mode.setTextColor(PH);
        new Thread(() -> {
            int ok = 0, bad = 0, n = 0;
            for (Uri u : uris) {
                n++;
                final String msg = "DOWNLOADING " + n + "/" + uris.size() + "...";
                ui.post(() -> mode.setText(msg));
                try { copyIn(u); ok++; } catch (Exception e) { bad++; }
            }
            final int fOk = ok, fBad = bad;
            ui.post(() -> {
                scanAsync();
                if (fBad > 0) fail("ADDED " + fOk + "  //  " + fBad + " FAILED - CHECK WIFI");
                else mode.setText("ADDED " + fOk + " FILE(S)  +++");
            });
        }).start();
    }

    void copyIn(Uri u) throws Exception {
        String mime = getContentResolver().getType(u);
        String name = "document";
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) name = c.getString(0);
        }
        name = name.replaceAll("[\\\\/:*?\"<>|]", "_");
        InputStream in;
        if (GDOC.equals(mime) || typeOf(name) == null) {
            // Google Doc (or unknown): ask Drive for a DOCX export
            android.content.res.AssetFileDescriptor afd =
                    getContentResolver().openTypedAssetFileDescriptor(u, DOCX_MIME, null);
            if (afd == null) throw new Exception("no export");
            in = afd.createInputStream();
            if (!name.toLowerCase(Locale.US).endsWith(".docx")) name = name + ".docx";
        } else {
            in = getContentResolver().openInputStream(u);
        }
        File out = new File(libDir(), name);
        File tmp = new File(libDir(), name + ".part");
        try (InputStream src = in; OutputStream dst = new FileOutputStream(tmp)) {
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = src.read(buf)) > 0) dst.write(buf, 0, r);
        }
        if (out.exists()) out.delete();
        if (!tmp.renameTo(out)) throw new Exception("rename");
        prefs.edit().putString("src_" + name, u.toString()).apply();
    }

    /** Re-downloads every file that came from Drive, to pick up edits. */
    void syncAll() {
        List<Uri> uris = new ArrayList<>();
        for (java.util.Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
            if (e.getKey().startsWith("src_")) uris.add(Uri.parse(String.valueOf(e.getValue())));
        }
        if (uris.isEmpty()) { mode.setText("NOTHING TO SYNC - TAP ADD FROM DRIVE"); return; }
        importAsync(uris);
    }

    void removeSelected() {
        if (shown.isEmpty()) return;
        Doc d = shown.get(selected);
        if (openDoc != null && openDoc.file.equals(d.file)) { closePdf(); openDoc = null; }
        d.file.delete();
        prefs.edit().remove("src_" + d.name).remove("page_" + d.name).remove("scroll_" + d.name)
                .remove("pos_" + d.name).apply();
        scanAsync();
        mode.setText("REMOVED " + d.name.toUpperCase(Locale.US));
    }

    void scanAsync() {
        List<Doc> found = new ArrayList<>();
        File[] fs = libDir().listFiles();
        if (fs != null) for (File f : fs) {
            String type = typeOf(f.getName());
            if (type == null) continue;
            Doc d = new Doc();
            d.name = f.getName(); d.type = type; d.size = f.length(); d.file = f;
            found.add(d);
        }
        Collections.sort(found, (a, b2) -> a.name.compareToIgnoreCase(b2.name));
        allDocs.clear();
        allDocs.addAll(found);
        applyFilter();
        if (activeTab == 0) mode.setText("LIBRARY // " + allDocs.size() + " FILES");
    }

    static String typeOf(String name) {
        if (name == null) return null;
        String n = name.toLowerCase(Locale.US);
        if (n.endsWith(".pdf")) return "pdf";
        if (n.endsWith(".docx")) return "docx";
        return null;
    }

    // =====================================================================
    // READ tab
    View buildReader() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);

        readScroll = new ScrollView(this);
        readScroll.setBackgroundColor(BG);
        readScroll.setFillViewport(true);
        FrameLayout holder = new FrameLayout(this);

        pageImage = new ImageView(this);
        pageImage.setAdjustViewBounds(true);
        pageImage.setScaleType(ImageView.ScaleType.FIT_START);
        pageImage.setColorFilter(phosphorFilter());
        holder.addView(pageImage, new FrameLayout.LayoutParams(-1, -2));

        docText = label("", 24, PH);
        docText.setLineSpacing(0, 1.15f);
        docText.setPadding(dp(10), dp(6), dp(10), dp(40));
        docText.setTextIsSelectable(false);
        holder.addView(docText, new FrameLayout.LayoutParams(-1, -2));

        readScroll.addView(holder);
        readScroll.setOnScrollChangeListener((sv, x, y, ox, oy) -> updatePos());

        // tap left third = back, right third = forward
        readScroll.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY; long downT;
            public boolean onTouch(View view, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) { downX = e.getX(); downY = e.getY(); downT = System.currentTimeMillis(); }
                if (e.getAction() == MotionEvent.ACTION_UP) {
                    boolean tap = Math.abs(e.getX() - downX) < dp(12) && Math.abs(e.getY() - downY) < dp(12)
                            && System.currentTimeMillis() - downT < 300;
                    if (tap) {
                        float w = view.getWidth();
                        if (e.getX() < w / 3f) { step(-1); return true; }
                        if (e.getX() > w * 2f / 3f) { step(1); return true; }
                    }
                }
                return false;
            }
        });
        v.addView(readScroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout nav = new LinearLayout(this);
        nav.setPadding(0, dp(6), 0, 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        nav.addView(button("<< BACK", x -> step(-1)), lp);
        nav.addView(button("LIBRARY", x -> showTab(0)), lp);
        nav.addView(button("NEXT >>", x -> step(1)), lp);
        v.addView(nav);
        return v;
    }

    /** Turns a white page with black text into glowing green text on near-black. */
    static ColorMatrixColorFilter phosphorFilter() {
        float[] bg = {0x07, 0x12, 0x07};
        float[] fg = {0x33, 0xff, 0x66};
        float[] m = new float[20];
        for (int c = 0; c < 3; c++) {
            float span = (fg[c] - bg[c]) / 255f;
            m[c * 5] = -span * 0.299f;
            m[c * 5 + 1] = -span * 0.587f;
            m[c * 5 + 2] = -span * 0.114f;
            m[c * 5 + 4] = fg[c];
        }
        m[18] = 1f; // keep alpha
        return new ColorMatrixColorFilter(new ColorMatrix(m));
    }

    void open(Doc d, boolean switchTab) {
        closePdf();
        openDoc = d;
        prefs.edit().putString("last", d.name).apply();
        pageImage.setImageDrawable(null);
        docText.setText("");
        if (switchTab) showTab(1);
        mode.setText("LOADING...");
        if (d.type.equals("pdf")) openPdf(d); else openDocx(d);
    }

    void closePdf() {
        try { if (pdf != null) pdf.close(); } catch (Exception ignored) { }
        try { if (pfd != null) pfd.close(); } catch (Exception ignored) { }
        pdf = null; pfd = null;
        if (pageBmp != null) { pageImage.setImageDrawable(null); pageBmp.recycle(); pageBmp = null; }
    }

    void openPdf(Doc d) {
        try {
            pfd = ParcelFileDescriptor.open(d.file, ParcelFileDescriptor.MODE_READ_ONLY);
            pdf = new PdfRenderer(pfd);
            pageImage.setVisibility(View.VISIBLE);
            docText.setVisibility(View.GONE);
            int saved = prefs.getInt("page_" + d.name, 0);
            page = Math.max(0, Math.min(saved, pdf.getPageCount() - 1));
            renderPage();
        } catch (Exception e) {
            fail("COULD NOT OPEN PDF (" + e.getClass().getSimpleName() + ")");
        }
    }

    void renderPage() {
        if (pdf == null) return;
        try {
            PdfRenderer.Page p = pdf.openPage(page);
            int w = Math.max(400, readScroll.getWidth() > 0 ? readScroll.getWidth() : getResources().getDisplayMetrics().widthPixels);
            int h = (int) ((long) w * p.getHeight() / Math.max(1, p.getWidth()));
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bmp.eraseColor(Color.WHITE);
            p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            p.close();
            Bitmap old = pageBmp;
            pageBmp = bmp;
            pageImage.setImageBitmap(bmp);
            if (old != null) old.recycle();
            readScroll.scrollTo(0, 0);
            String pos = "PAGE " + (page + 1) + "/" + pdf.getPageCount();
            prefs.edit().putInt("page_" + openDoc.name, page).putString("pos_" + openDoc.name, pos).apply();
            mode.setText("READING // " + openDoc.name.toUpperCase(Locale.US));
            updatePos();
        } catch (Exception e) {
            fail("PAGE RENDER FAILED (" + e.getClass().getSimpleName() + ")");
        }
    }

    void openDocx(Doc d) {
        pageImage.setVisibility(View.GONE);
        docText.setVisibility(View.VISIBLE);
        new Thread(() -> {
            try {
                CharSequence text = parseDocx(d.file);
                ui.post(() -> {
                    docText.setText(text);
                    mode.setText("READING // " + d.name.toUpperCase(Locale.US));
                    final int pct = prefs.getInt("scroll_" + d.name, 0);
                    docText.post(() -> {
                        int max = Math.max(0, docText.getHeight() - readScroll.getHeight());
                        readScroll.scrollTo(0, max * pct / 1000);
                        updatePos();
                    });
                });
            } catch (Exception e) {
                ui.post(() -> fail("COULD NOT READ DOCX (" + e.getClass().getSimpleName() + ")"));
            }
        }).start();
    }

    /** Pulls paragraphs out of word/document.xml. Headings get bold + bigger text. */
    CharSequence parseDocx(File f) throws Exception {
        SpannableStringBuilder out = new SpannableStringBuilder();
        try (InputStream in = new FileInputStream(f);
             ZipInputStream zip = new ZipInputStream(in)) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                if (!e.getName().equals("word/document.xml")) continue;
                XmlPullParser x = Xml.newPullParser();
                x.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
                x.setInput(zip, "UTF-8");
                int paraStart = 0;
                boolean heading = false, inText = false;
                int ev;
                while ((ev = x.next()) != XmlPullParser.END_DOCUMENT) {
                    String tag = x.getName();
                    if (ev == XmlPullParser.START_TAG) {
                        if ("w:p".equals(tag)) { paraStart = out.length(); heading = false; }
                        else if ("w:pStyle".equals(tag)) {
                            String val = x.getAttributeValue(null, "w:val");
                            if (val != null) {
                                String lv = val.toLowerCase(Locale.US);
                                heading = lv.startsWith("heading") || lv.equals("title");
                            }
                        }
                        else if ("w:t".equals(tag)) inText = true;
                        else if ("w:tab".equals(tag)) out.append("    ");
                        else if ("w:br".equals(tag)) out.append('\n');
                    } else if (ev == XmlPullParser.TEXT && inText) {
                        out.append(x.getText());
                    } else if (ev == XmlPullParser.END_TAG) {
                        if ("w:t".equals(tag)) inText = false;
                        else if ("w:p".equals(tag)) {
                            if (heading && out.length() > paraStart) {
                                out.setSpan(new StyleSpan(Typeface.BOLD), paraStart, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                                out.setSpan(new RelativeSizeSpan(1.35f), paraStart, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                            }
                            out.append("\n\n");
                        }
                    }
                }
                break;
            }
        }
        if (out.length() == 0) out.append("(This file has no readable text.)");
        return out;
    }

    void step(int dir) {
        if (openDoc == null) return;
        if (pdf != null) {
            // scroll inside a tall page first, then change page
            int max = Math.max(0, pageImage.getHeight() - readScroll.getHeight());
            int y = readScroll.getScrollY();
            if (dir > 0 && y < max - 4) { readScroll.smoothScrollTo(0, Math.min(max, y + (int) (readScroll.getHeight() * 0.9f))); return; }
            if (dir < 0 && y > 4) { readScroll.smoothScrollTo(0, Math.max(0, y - (int) (readScroll.getHeight() * 0.9f))); return; }
            int np = page + dir;
            if (np < 0 || np >= pdf.getPageCount()) return;
            page = np;
            renderPage();
        } else {
            int jump = (int) (readScroll.getHeight() * 0.9f);
            readScroll.smoothScrollBy(0, dir * jump);
        }
    }

    void fail(String msg) {
        mode.setText(msg);
        mode.setTextColor(RED);
        ui.postDelayed(() -> mode.setTextColor(DIM), 4000);
    }

    void updatePos() {
        if (segPos == null) return;
        if (openDoc == null) { segPos.setText("NO FILE"); return; }
        if (pdf != null) { segPos.setText("PG " + (page + 1) + "/" + pdf.getPageCount()); return; }
        int max = Math.max(1, docText.getHeight() - readScroll.getHeight());
        int pct = Math.max(0, Math.min(1000, readScroll.getScrollY() * 1000 / max));
        segPos.setText((pct / 10) + "% READ");
        if (docText.getText().length() > 0) {
            prefs.edit().putInt("scroll_" + openDoc.name, pct).putString("pos_" + openDoc.name, (pct / 10) + "%").apply();
        }
    }

    // =====================================================================
    // SYS tab
    View buildSys() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        sysText = label("", 24, PH);
        ScrollView s = new ScrollView(this);
        s.addView(sysText);
        v.addView(s, new LinearLayout.LayoutParams(-1, 0, 1f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(4), 0, dp(4));
        v.addView(button("SET AS HOME SCREEN / SWITCH BACK", x -> {
            try { startActivity(new Intent(Settings.ACTION_HOME_SETTINGS)); } catch (Exception e) { fail("NOT AVAILABLE"); }
        }), lp);
        v.addView(button("OPEN ANDROID SETTINGS", x -> {
            try { startActivity(new Intent(Settings.ACTION_SETTINGS)); } catch (Exception e) { fail("NOT AVAILABLE"); }
        }), lp);
        v.addView(button("+ ADD FROM DRIVE", x -> pickFromDrive()), lp);
        return v;
    }

    void refreshSys() {
        if (sysText == null) return;
        ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        Runtime rt = Runtime.getRuntime();
        long appMb = (rt.totalMemory() - rt.freeMemory()) / 1048576;
        StringBuilder s = new StringBuilder();
        s.append("DEVICE      ").append(android.os.Build.MODEL).append('\n');
        s.append("ANDROID     ").append(android.os.Build.VERSION.RELEASE).append('\n');
        s.append("RAM FREE    ").append(mi.availMem / 1048576).append(" / ").append(mi.totalMem / 1048576).append(" MB\n");
        s.append("RAM STATE   ").append(mi.lowMemory ? "LOW  ---" : "OK   +++").append('\n');
        s.append("THIS APP    ").append(appMb).append(" MB\n");
        s.append("FILES       ").append(allDocs.size()).append('\n');
        s.append("\nTip: set this app as the home screen to turn the tablet into a dedicated reader. Use the same button to switch back.");
        sysText.setText(s);
    }

    // =====================================================================
    // status bar clock / battery / memory, every 20 s
    void tick() {
        try {
            Intent bat = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            int lvl = bat == null ? -1 : bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = bat == null ? 100 : bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int pct = lvl < 0 ? -1 : lvl * 100 / Math.max(1, scale);
            segBattery.setText("BAT " + (pct < 0 ? "?" : pct + "%"));
            segBattery.setTextColor(pct >= 0 && pct <= 15 ? RED : pct >= 0 && pct <= 30 ? AMBER : PH);

            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            int freePct = (int) (mi.availMem * 100 / Math.max(1, mi.totalMem));
            segMem.setText("RAM " + freePct + "% FREE" + (mi.lowMemory ? " CHECK" : ""));
            segMem.setTextColor(mi.lowMemory || freePct < 10 ? RED : freePct < 20 ? AMBER : PH);

            segClock.setText(new SimpleDateFormat("EEE h:mm a", Locale.US).format(new Date()).toUpperCase(Locale.US));
        } catch (Exception ignored) { }
        updatePos();
        if (activeTab == 2) refreshSys();
        ui.postDelayed(this::tick, 20000);
    }
}
