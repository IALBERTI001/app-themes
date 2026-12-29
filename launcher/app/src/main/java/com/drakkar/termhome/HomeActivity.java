package com.drakkar.termhome;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.WallpaperManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Terminal Home: a retro green terminal home screen for Android.
 * Swipe left or right to move between tabs (see SwipeRoot).
 * Tabs: HOME (clock, gauges, pinned apps), APPS, GAMES (list + detail), SYS (status + quick settings).
 */
public class HomeActivity extends Activity {

    static final int BG = Color.parseColor("#071207");
    static final int PANEL = Color.parseColor("#D9071207");   // see-through so the wallpaper grid shows
    static final int PH = Color.parseColor("#33ff66");
    static final int DIM = Color.parseColor("#1f9940");
    static final int BAR = Color.parseColor("#0e2a12");
    static final int AMBER = Color.parseColor("#ffb000");
    static final int RED = Color.parseColor("#ff4040");

    static final int T_HOME = 0, T_APPS = 1, T_GAMES = 2, T_SYS = 3;

    Typeface font;
    SharedPreferences prefs;
    final Handler ui = new Handler(Looper.getMainLooper());
    boolean booted = false;

    // data
    static class App { String label, pkg, cls, version; boolean game; Drawable icon; }
    final List<App> apps = new ArrayList<>();
    final List<App> shown = new ArrayList<>();
    Set<String> favs = new HashSet<>();

    // ui state
    int activeTab = T_HOME, sub = 0, selected = 0;
    String query = "";
    TextView[] tabs = new TextView[4];
    TextView[] subTabs = new TextView[3];
    TextView mode, segBat, segRam, segNet, segClock;
    FrameLayout body;
    SwipeRoot root;
    EditText search;
    View homeView, listView, sysView;
    ListView list;
    AppAdapter adapter;
    LinearLayout detail;
    LinearLayout subRow;
    TextView clockBig, dateLine, greet, gauges, sysText;
    GridLayout favGrid;
    ScrollView favScroll;
    int favW = -1;

    ColorMatrixColorFilter iconTint;

    // =====================================================================
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("home", MODE_PRIVATE);
        favs = new HashSet<>(prefs.getStringSet("favs", new HashSet<>()));
        try { font = Typeface.createFromAsset(getAssets(), "vt323.ttf"); } catch (Exception e) { font = Typeface.MONOSPACE; }
        iconTint = greenTint();
        getWindow().setNavigationBarColor(BG);
        buildUi();
        hideStatusBar();
        loadAppsAsync();
        watchNetwork();
        tick();
        Updater.pending(this, prefs); // clears a leftover APK after a successful update
        if (!prefs.getBoolean("wall_done", false)) applyWallpapers(true);
        else LockWall.sync(this, prefs, false); // new lock art after an update, or wrong orientation
        LockWall.watch(this, prefs);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (clearPending) clearSearch();
        hideStatusBar();
        loadAppsAsync();
        tick();
        Updater.resume(this, prefs, updStatus);
        Updater.check(this, prefs, false, updStatus);
    }

    // Self-update messages go to the mode line: dim = info, amber = update, red = failed.
    final Updater.Status updStatus = (msg, level) -> ui.post(() -> {
        if (mode == null) return;
        mode.setText(msg);
        mode.setTextColor(level == 2 ? RED : level == 1 ? AMBER : PH);
        if (level == 0) ui.postDelayed(() -> mode.setTextColor(DIM), 4000);
    });

    @Override
    protected void onStop() {
        super.onStop();
        if (clearPending) clearSearch();
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        // Home button pressed while already home: go to the HOME tab
        showTab(T_HOME);
    }

    @Override
    public void onBackPressed() {
        if (activeTab != T_HOME) showTab(T_HOME);
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        LockWall.sync(this, prefs, false);
        int keep = activeTab;
        buildUi();
        refreshLists();
        showTab(keep);
    }

    void hideStatusBar() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.statusBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        }
    }

    // =====================================================================
    // helpers
    int dp(int v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    // Phones and other narrow screens (portrait phone is about 360-420dp wide).
    boolean narrow() {
        return getResources().getConfiguration().screenWidthDp < 600;
    }
    boolean wide() {
        return getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    TextView label(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color); t.setTypeface(font);
        return t;
    }

    GradientDrawable box(int fill, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setStroke(dp(2), stroke);
        return g;
    }

    TextView button(String s, View.OnClickListener l) {
        TextView t = label(s, 22, PH);
        t.setTypeface(font, Typeface.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setPadding(dp(10), dp(10), dp(10), dp(10));
        t.setBackground(box(BG, PH));
        t.setOnClickListener(l);
        return t;
    }

    TextView seg(LinearLayout parent) {
        boolean n = narrow();
        TextView t = label("", n ? 16 : 20, PH);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setPadding(dp(n ? 2 : 6), dp(4), dp(n ? 2 : 6), dp(4));
        GradientDrawable g = new GradientDrawable();
        g.setColor(BAR); g.setStroke(dp(1), PH);
        t.setBackground(g);
        // On a narrow screen the box has a fixed height and the text shrinks
        // to fit its width, so nothing is cut off.
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, n ? dp(32) : -2, 1f);
        if (n) t.setAutoSizeTextTypeUniformWithConfiguration(9, 16, 1, TypedValue.COMPLEX_UNIT_SP);
        lp.setMargins(dp(n ? 2 : 3), 0, dp(n ? 2 : 3), 0);
        parent.addView(t, lp);
        return t;
    }

    /** Makes any app icon glow green: brightness kept, color replaced. */
    static ColorMatrixColorFilter greenTint() {
        float[] fg = {0x33 / 255f, 1f, 0x66 / 255f};
        float[] m = new float[20];
        for (int c = 0; c < 3; c++) {
            float k = fg[c] * 1.35f;
            m[c * 5] = 0.299f * k; m[c * 5 + 1] = 0.587f * k; m[c * 5 + 2] = 0.114f * k;
            m[c * 5 + 4] = c == 1 ? 18 : 6;
        }
        m[18] = 1f;
        return new ColorMatrixColorFilter(new ColorMatrix(m));
    }

    ImageView icon(Drawable d, int sizeDp) {
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(d);
        iv.setColorFilter(iconTint);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return iv;
    }

    /** Scanline overlay drawn over the whole screen for the CRT look. Touches pass through. */
    class Scanlines extends View {
        final Paint p = new Paint();
        Scanlines(Context c) { super(c); p.setColor(Color.argb(38, 0, 0, 0)); setClickable(false); setFocusable(false); }
        @Override protected void onDraw(Canvas c) {
            int step = dp(3);
            for (int y = 0; y < getHeight(); y += step) c.drawRect(0, y, getWidth(), y + Math.max(1, step / 3), p);
        }
    }

    // =====================================================================
    void buildUi() {
        FrameLayout frame = new FrameLayout(this);

        root = new SwipeRoot(this, pager);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFocusableInTouchMode(true); // takes the focus when the search bar gives it up
        root.setBackgroundColor(PANEL);
        root.setPadding(dp(14), dp(12), dp(14), dp(8));

        LinearLayout tabBar = new LinearLayout(this);
        String[] names = {"HOME", "APPS", "GAMES", "SYS"};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            TextView t = label(names[i], 32, DIM);
            t.setTypeface(font, Typeface.BOLD);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(8), dp(2), dp(8), dp(2));
            t.setOnClickListener(v -> showTab(idx));
            tabBar.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
            tabs[i] = t;
        }
        root.addView(tabBar);
        View rule = new View(this);
        rule.setBackgroundColor(PH);
        root.addView(rule, new LinearLayout.LayoutParams(-1, dp(2)));

        mode = label("ONLINE", 20, DIM);
        mode.setGravity(Gravity.CENTER);
        mode.setPadding(0, dp(4), 0, dp(4));
        root.addView(mode);

        body = new FrameLayout(this);
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout status = new LinearLayout(this);
        status.setPadding(0, dp(6), 0, 0);
        segBat = seg(status); segRam = seg(status); segNet = seg(status); segClock = seg(status);
        root.addView(status);

        homeView = buildHome();
        listView = buildList();
        sysView = buildSys();
        body.addView(homeView);
        body.addView(listView);
        body.addView(sysView);

        frame.addView(root);
        frame.addView(new Scanlines(this), new FrameLayout.LayoutParams(-1, -1));
        if (!booted) frame.addView(bootScreen(), new FrameLayout.LayoutParams(-1, -1));
        setContentView(frame);
        showTab(activeTab);
        tick();
    }

    /** 1.5 second boot text on first start. Tap to skip. */
    View bootScreen() {
        booted = true;
        TextView t = label("", 26, PH);
        t.setBackgroundColor(BG);
        t.setPadding(dp(30), dp(40), dp(30), dp(30));
        String[] lines = {"TERMINAL HOME v1.0", "", "> MEMORY CHECK ........ OK", "> STORAGE LINK ........ OK",
                "> RADIO LINK .......... OK", "> LOADING APPS ........ OK", "", "> WELCOME, DRAKKAR_"};
        for (int i = 0; i < lines.length; i++) {
            final int n = i;
            ui.postDelayed(() -> t.append(lines[n] + "\n"), 150L * i);
        }
        t.setOnClickListener(v -> ((ViewGroup) v.getParent()).removeView(v));
        ui.postDelayed(() -> { if (t.getParent() != null) ((ViewGroup) t.getParent()).removeView(t); }, 150L * lines.length + 500);
        return t;
    }

    // Swiping: one step left or right in the tab bar. It stops at HOME and SYS.
    final SwipeRoot.Pager pager = new SwipeRoot.Pager() {
        public View page() { return body; }
        public boolean canGo(int dir) { int t = activeTab + dir; return t >= T_HOME && t <= T_SYS; }
        public void go(int dir) { showTab(activeTab + dir); }
        public boolean allowAt(int x, int y) {
            // While he edits typed text, a sideways drag on the search bar moves the cursor.
            if (search == null || !search.isShown() || !search.isFocused() || search.length() == 0) return true;
            Rect r = new Rect();
            int[] at = new int[2];
            search.getLocationOnScreen(at);
            r.set(at[0], at[1], at[0] + search.getWidth(), at[1] + search.getHeight());
            return !r.contains(x, y);
        }
    };

    void showTab(int i) {
        activeTab = i;
        if (i == T_HOME || i == T_SYS) hideKeyboard(); // no search bar on these tabs
        for (int k = 0; k < 4; k++) {
            boolean on = k == i;
            tabs[k].setBackground(on ? box(BG, PH) : null);
            tabs[k].setTextColor(on ? PH : DIM);
        }
        homeView.setVisibility(i == T_HOME ? View.VISIBLE : View.GONE);
        listView.setVisibility(i == T_APPS || i == T_GAMES ? View.VISIBLE : View.GONE);
        sysView.setVisibility(i == T_SYS ? View.VISIBLE : View.GONE);
        subRow.setVisibility(i == T_APPS ? View.VISIBLE : View.GONE);
        if (i == T_APPS || i == T_GAMES) { selected = 0; refreshLists(); }
        if (i == T_HOME) { mode.setText("ONLINE"); refreshHome(); }
        if (i == T_SYS) { mode.setText("SYSTEM STATUS"); refreshSys(); }
    }

    // =====================================================================
    // HOME tab
    View buildHome() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(wide() ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setPadding(dp(8), dp(8), dp(8), dp(8));
        clockBig = label("", 110, PH);
        clockBig.setTypeface(font, Typeface.BOLD);
        clockBig.setShadowLayer(dp(10), 0, 0, PH);
        dateLine = label("", 30, PH);
        greet = label("", 26, DIM);
        gauges = label("", 24, PH);
        gauges.setPadding(0, dp(14), 0, 0);
        left.addView(clockBig);
        left.addView(dateLine);
        left.addView(greet);
        left.addView(gauges);

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(dp(8), dp(8), dp(8), dp(8));
        right.addView(label("PINNED", 26, DIM));
        favGrid = new GridLayout(this);
        favGrid.setColumnCount(3);
        favScroll = new ScrollView(this);
        favScroll.addView(favGrid);
        favW = -1;
        // Columns depend on the real width of the panel, which is only known
        // after layout. Refill the grid whenever that width changes.
        favScroll.addOnLayoutChangeListener((vv, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != favW) { favW = r - l; vv.post(this::fillFavs); }
        });
        right.addView(favScroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        if (wide()) {
            v.addView(left, new LinearLayout.LayoutParams(0, -1, 1.1f));
            v.addView(right, new LinearLayout.LayoutParams(0, -1, 1f));
        } else {
            v.addView(left, new LinearLayout.LayoutParams(-1, -2));
            v.addView(right, new LinearLayout.LayoutParams(-1, 0, 1f));
        }
        return v;
    }

    void refreshHome() {
        if (clockBig == null) return;
        Date now = new Date();
        clockBig.setText(new SimpleDateFormat("h:mm", Locale.US).format(now));
        dateLine.setText(new SimpleDateFormat("EEEE, MMM d", Locale.US).format(now).toUpperCase(Locale.US)
                + "  " + new SimpleDateFormat("a", Locale.US).format(now));
        int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        greet.setText("> " + (h < 12 ? "GOOD MORNING" : h < 18 ? "GOOD AFTERNOON" : "GOOD EVENING") + ", DRAKKAR_");

        int bat = battery();
        int ram = ramFreePct();
        int disk = diskFreePct();
        gauges.setText("BATTERY  " + gauge(bat) + " " + bat + "%\n"
                + "RAM FREE " + gauge(ram) + " " + ram + "%\n"
                + "STORAGE  " + gauge(disk) + " " + disk + "% FREE");

        fillFavs();
    }

    void fillFavs() {
        if (favGrid == null) return;
        favGrid.removeAllViews();
        float dens = getResources().getDisplayMetrics().density;
        int gap = dp(5);
        int avail = favScroll != null ? favScroll.getWidth() : 0;
        if (avail <= 0) avail = getResources().getDisplayMetrics().widthPixels / (wide() ? 2 : 1) - dp(16);
        // About 104dp per tile: 3 columns on a phone, more on a tablet.
        int cols = Math.max(3, Math.min(6, avail / dp(104)));
        int cell = Math.max(dp(60), avail / cols - 2 * gap);
        int cellDp = (int) (cell / dens);
        int iconDp = Math.max(32, Math.min(56, cellDp - 48));
        favGrid.setColumnCount(cols);
        int count = 0;
        for (App a : apps) {
            if (!favs.contains(a.pkg)) continue;
            count++;
            LinearLayout tile = new LinearLayout(this);
            tile.setOrientation(LinearLayout.VERTICAL);
            tile.setGravity(Gravity.CENTER);
            tile.setPadding(dp(4), dp(6), dp(4), dp(6));
            tile.setBackground(box(BG, DIM));
            tile.addView(icon(a.icon, iconDp));
            TextView name = label(a.label, cellDp < 96 ? 16 : 18, PH);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            name.setGravity(Gravity.CENTER);
            tile.addView(name, new LinearLayout.LayoutParams(-1, -2));
            tile.setOnClickListener(x -> launch(a));
            tile.setOnLongClickListener(x -> { root.ignoreGesture(); toggleFav(a); return true; });
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = cell; lp.height = cell;
            lp.setMargins(gap, gap, gap, gap);
            favGrid.addView(tile, lp);
        }
        if (count == 0 && !apps.isEmpty()) {
            TextView hint = label("No pinned apps yet.\nGo to APPS and tap PIN\non the apps you use most.", 22, DIM);
            GridLayout.LayoutParams hl = new GridLayout.LayoutParams(GridLayout.spec(0), GridLayout.spec(0, cols));
            favGrid.addView(hint, hl);
        }
    }

    static String gauge(int pct) {
        int n = Math.max(0, Math.min(10, Math.round(pct / 10f)));
        StringBuilder s = new StringBuilder("[");
        for (int i = 0; i < 10; i++) s.append(i < n ? '#' : '.');
        return s.append(']').toString();
    }

    // =====================================================================
    // APPS / GAMES tab: search + sub-tabs + list on the left, detail on the right
    View buildList() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);

        subRow = new LinearLayout(this);
        subRow.setGravity(Gravity.CENTER);
        String[] sn = {"ALL", "PINNED", "RECENT"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView t = label(sn[i], 24, DIM);
            t.setPadding(dp(18), dp(2), dp(18), dp(2));
            t.setOnClickListener(x -> { sub = idx; selected = 0; refreshLists(); });
            subRow.addView(t);
            subTabs[i] = t;
        }
        v.addView(subRow);

        search = new EditText(this);
        search.setHint("> SEARCH_");
        search.setHintTextColor(DIM);
        search.setTextColor(PH);
        search.setTypeface(font);
        search.setTextSize(22);
        search.setSingleLine(true);
        search.setBackground(box(BG, DIM));
        search.setPadding(dp(10), dp(6), dp(10), dp(6));
        search.setText(query);
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b2, int c) { }
            public void onTextChanged(CharSequence s, int a, int b2, int c) { }
            public void afterTextChanged(Editable e) { query = e.toString().trim().toLowerCase(Locale.US); selected = 0; refreshLists(); }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.setMargins(0, dp(4), 0, dp(6));
        v.addView(search, slp);

        LinearLayout split = new LinearLayout(this);
        split.setOrientation(wide() ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);

        list = new ListView(this);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setBackgroundColor(Color.TRANSPARENT);
        adapter = new AppAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, view, pos, id) -> {
            if (pos == selected) launch(shown.get(pos));
            else { selected = pos; adapter.notifyDataSetChanged(); showDetail(); }
        });
        list.setOnItemLongClickListener((p, view, pos, id) -> { root.ignoreGesture(); toggleFav(shown.get(pos)); return true; });

        detail = new LinearLayout(this);
        detail.setOrientation(LinearLayout.VERTICAL);
        detail.setPadding(dp(14), dp(4), dp(4), dp(4));

        View sep = new View(this);
        sep.setBackgroundColor(DIM);
        if (wide()) {
            split.addView(list, new LinearLayout.LayoutParams(0, -1, 1.2f));
            split.addView(sep, new LinearLayout.LayoutParams(dp(2), -1));
            split.addView(detail, new LinearLayout.LayoutParams(0, -1, 1f));
        } else {
            split.addView(list, new LinearLayout.LayoutParams(-1, 0, 1.4f));
            split.addView(sep, new LinearLayout.LayoutParams(-1, dp(2)));
            split.addView(detail, new LinearLayout.LayoutParams(-1, 0, 1f));
        }
        v.addView(split, new LinearLayout.LayoutParams(-1, 0, 1f));
        return v;
    }

    class AppAdapter extends BaseAdapter {
        public int getCount() { return shown.size(); }
        public Object getItem(int p) { return shown.get(p); }
        public long getItemId(int p) { return p; }
        public View getView(int p, View cv, ViewGroup parent) {
            App a = shown.get(p);
            boolean sel = p == selected;
            LinearLayout row = new LinearLayout(HomeActivity.this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(8), dp(6), dp(8), dp(6));
            row.setBackgroundColor(sel ? PH : Color.TRANSPARENT);
            ImageView iv = icon(a.icon, 34);
            if (sel) iv.setColorFilter(Color.argb(255, 7, 18, 7), android.graphics.PorterDuff.Mode.SRC_IN);
            row.addView(iv);
            TextView t = label((favs.contains(a.pkg) ? "* " : "  ") + a.label, 24, sel ? BG : PH);
            t.setTypeface(font, sel ? Typeface.BOLD : Typeface.NORMAL);
            t.setSingleLine(true);
            t.setPadding(dp(12), 0, 0, 0);
            row.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
            return row;
        }
    }

    void refreshLists() {
        if (adapter == null) return;
        shown.clear();
        List<String> recent = recentList();
        if (activeTab == T_APPS && sub == 2) {
            for (String pkg : recent) for (App a : apps) if (a.pkg.equals(pkg) && match(a)) shown.add(a);
        } else {
            for (App a : apps) {
                if (activeTab == T_GAMES && !a.game) continue;
                if (activeTab == T_APPS && sub == 1 && !favs.contains(a.pkg)) continue;
                if (match(a)) shown.add(a);
            }
        }
        for (int i = 0; i < 3; i++) subTabs[i].setTextColor(i == sub ? PH : DIM);
        if (selected >= shown.size()) selected = 0;
        adapter.notifyDataSetChanged();
        if (activeTab == T_APPS || activeTab == T_GAMES)
            mode.setText((activeTab == T_GAMES ? "GAMES // " : "APPS // ") + shown.size() + " FOUND");
        showDetail();
    }

    boolean match(App a) { return query.isEmpty() || a.label.toLowerCase(Locale.US).contains(query); }

    void showDetail() {
        detail.removeAllViews();
        if (shown.isEmpty()) {
            detail.addView(label(apps.isEmpty() ? "LOADING APPS..." : "NOTHING HERE.", 24, DIM));
            return;
        }
        App a = shown.get(selected);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(icon(a.icon, wide() ? 96 : 72));
        TextView name = label(a.label.toUpperCase(Locale.US), 30, PH);
        name.setTypeface(font, Typeface.BOLD);
        name.setPadding(dp(14), 0, 0, 0);
        top.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
        detail.addView(top);

        TextView info = label("TYPE     " + (a.game ? "GAME" : "APP") + "\n"
                + "VERSION  " + (a.version == null ? "?" : a.version) + "\n"
                + "PINNED   " + (favs.contains(a.pkg) ? "YES  +++" : "NO") + "\n"
                + "ID       " + a.pkg, 22, PH);
        info.setPadding(0, dp(10), 0, dp(10));
        ScrollView is = new ScrollView(this);
        is.addView(info);
        detail.addView(is, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout btns = new LinearLayout(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        btns.addView(button("LAUNCH", x -> launch(a)), lp);
        btns.addView(button(favs.contains(a.pkg) ? "UNPIN" : "PIN", x -> toggleFav(a)), lp);
        btns.addView(button("INFO", x -> {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.pkg)));
            } catch (Exception e) { fail("NOT AVAILABLE"); }
        }), lp);
        detail.addView(btns);
    }

    void toggleFav(App a) {
        if (favs.contains(a.pkg)) favs.remove(a.pkg); else favs.add(a.pkg);
        prefs.edit().putStringSet("favs", new HashSet<>(favs)).apply();
        mode.setText((favs.contains(a.pkg) ? "PINNED " : "UNPINNED ") + a.label.toUpperCase(Locale.US));
        if (activeTab == T_HOME) refreshHome(); else refreshLists();
    }

    List<String> recentList() {
        List<String> out = new ArrayList<>();
        for (String s : prefs.getString("recent", "").split(",")) if (!s.isEmpty()) out.add(s);
        return out;
    }

    void launch(App a) {
        List<String> r = recentList();
        r.remove(a.pkg);
        r.add(0, a.pkg);
        while (r.size() > 20) r.remove(r.size() - 1);
        prefs.edit().putString("recent", String.join(",", r)).apply();
        try {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_LAUNCHER);
            i.setComponent(new ComponentName(a.pkg, a.cls));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            startActivity(i);
            mode.setText("LAUNCHING " + a.label.toUpperCase(Locale.US) + "...");
            hideKeyboard();
            // Empty the search bar once the app covers this screen, not now: the list would change
            // under his finger and a second tap could open a different app. The timer is for
            // split screen and pop-up windows, where this screen stays visible.
            clearPending = true;
            ui.removeCallbacks(clearLater);
            ui.postDelayed(clearLater, 1500);
        } catch (Exception e) {
            fail("COULD NOT LAUNCH " + a.label.toUpperCase(Locale.US));
        }
    }

    boolean clearPending = false;
    final Runnable clearLater = this::clearSearch;

    void clearSearch() {
        clearPending = false;
        ui.removeCallbacks(clearLater);
        if (search == null || search.length() == 0) return;
        search.setText(""); // the text watcher brings the full list back
        list.setSelection(0);
    }

    void hideKeyboard() {
        if (search == null || !search.isFocused()) return;
        InputMethodManager im = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (im != null) im.hideSoftInputFromWindow(search.getWindowToken(), 0);
        search.clearFocus();
    }

    void loadAppsAsync() {
        new Thread(() -> {
            PackageManager pm = getPackageManager();
            Intent q = new Intent(Intent.ACTION_MAIN);
            q.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> ris = pm.queryIntentActivities(q, 0);
            List<App> out = new ArrayList<>();
            for (ResolveInfo ri : ris) {
                if (ri.activityInfo == null || getPackageName().equals(ri.activityInfo.packageName)) continue;
                App a = new App();
                a.pkg = ri.activityInfo.packageName;
                a.cls = ri.activityInfo.name;
                a.label = String.valueOf(ri.loadLabel(pm));
                a.icon = ri.loadIcon(pm);
                ApplicationInfo ai = ri.activityInfo.applicationInfo;
                a.game = ai != null && (ai.category == ApplicationInfo.CATEGORY_GAME
                        || (ai.flags & ApplicationInfo.FLAG_IS_GAME) != 0);
                try {
                    PackageInfo pi = pm.getPackageInfo(a.pkg, 0);
                    a.version = pi.versionName;
                } catch (Exception ignored) { }
                out.add(a);
            }
            Collections.sort(out, (x, y) -> x.label.compareToIgnoreCase(y.label));
            ui.post(() -> {
                apps.clear();
                apps.addAll(out);
                if (activeTab == T_HOME) refreshHome(); else refreshLists();
            });
        }).start();
    }

    // =====================================================================
    // SYS tab
    View buildSys() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(wide() ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        sysText = label("", 24, PH);
        sysText.setPadding(dp(8), dp(4), dp(8), dp(4));
        ScrollView s = new ScrollView(this);
        s.addView(sysText);

        GridLayout g = new GridLayout(this);
        g.setColumnCount(2);
        String[][] items = {
                {"WI-FI", Settings.ACTION_WIFI_SETTINGS},
                {"BLUETOOTH", Settings.ACTION_BLUETOOTH_SETTINGS},
                {"DISPLAY", Settings.ACTION_DISPLAY_SETTINGS},
                {"SOUND", Settings.ACTION_SOUND_SETTINGS},
                {"BATTERY", Intent.ACTION_POWER_USAGE_SUMMARY},
                {"STORAGE", Settings.ACTION_INTERNAL_STORAGE_SETTINGS},
                {"ALL SETTINGS", Settings.ACTION_SETTINGS},
                {"HOME APP", Settings.ACTION_HOME_SETTINGS},
                {"CHECK UPDATE", "update"},
                {"LOCK COVER", "lockcover"},
        };
        for (String[] it : items) {
            String text = "lockcover".equals(it[1]) ? (LockActivity.enabled(prefs) ? "LOCK COVER: ON" : "LOCK COVER: OFF") : it[0];
            TextView btn = button(text, x -> {
                if ("update".equals(it[1])) { Updater.check(this, prefs, true, updStatus); return; }
                if ("lockcover".equals(it[1])) {
                    boolean on = !LockActivity.enabled(prefs);
                    prefs.edit().putBoolean("lock_overlay", on).apply();
                    ((TextView) x).setText(on ? "LOCK COVER: ON" : "LOCK COVER: OFF");
                    mode.setText(on ? "TERMINAL LOCK COVER ON  +++" : "LOCK COVER OFF");
                    mode.setTextColor(on ? PH : AMBER);
                    return;
                }
                try { startActivity(new Intent(it[1])); } catch (Exception e) { fail("NOT AVAILABLE"); }
            });
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED, 1f), GridLayout.spec(GridLayout.UNDEFINED, 1f));
            lp.width = 0;
            lp.setMargins(dp(4), dp(4), dp(4), dp(4));
            g.addView(btn, lp);
        }
        TextView wall = button("APPLY GREEN WALLPAPERS", x -> applyWallpapers(false));
        GridLayout.LayoutParams wlp = new GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(0, 2, 1f));
        wlp.width = 0;
        wlp.setMargins(dp(4), dp(4), dp(4), dp(4));
        g.addView(wall, wlp);
        ScrollView gs = new ScrollView(this);
        gs.addView(g);

        if (wide()) {
            v.addView(s, new LinearLayout.LayoutParams(0, -1, 1f));
            v.addView(gs, new LinearLayout.LayoutParams(0, -1, 1f));
        } else {
            v.addView(s, new LinearLayout.LayoutParams(-1, 0, 1f));
            v.addView(gs, new LinearLayout.LayoutParams(-1, 0, 1.2f));
        }
        return v;
    }

    String netLine() {
        int net = netLevel();
        String nt = netType();
        String t = nt.isEmpty() ? "" : nt + " ";
        return net == 2 ? t + "ONLINE +++" : net == 1 ? t + "NO INTERNET ---" : "OFFLINE ---";
    }

    void refreshSys() {
        if (sysText == null) return;
        ActivityManager.MemoryInfo mi = memInfo();
        StatFs st = new StatFs(Environment.getDataDirectory().getPath());
        long free = st.getAvailableBytes() / 1048576 / 1024, tot = st.getTotalBytes() / 1048576 / 1024;
        int bat = battery();
        sysText.setText("DEVICE    " + Build.MODEL + "\n"
                + "ANDROID   " + Build.VERSION.RELEASE + "\n\n"
                + "BATTERY   " + bat + "%  " + (bat <= 15 ? "CHECK ---" : "OK +++") + "\n"
                + "RAM FREE  " + mi.availMem / 1048576 + " / " + mi.totalMem / 1048576 + " MB  " + (mi.lowMemory ? "LOW ---" : "OK +++") + "\n"
                + "STORAGE   " + free + " / " + tot + " GB FREE\n"
                + "NETWORK   " + netLine() + "\n"
                + "APPS      " + apps.size() + "\n"
                + "BUILD     " + Updater.installed(this) + "  (AUTO-UPDATES)\n\n"
                + "TIP: Settings > Display > Dark theme ON makes Android menus match.");
    }

    void applyWallpapers(boolean firstRun) {
        mode.setText("APPLYING WALLPAPERS...");
        new Thread(() -> {
            boolean ok = true;
            try {
                WallpaperManager wm = WallpaperManager.getInstance(this);
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inScaled = false;
                Bitmap home = BitmapFactory.decodeResource(getResources(), R.drawable.wall_home, o);
                wm.setBitmap(home, null, true, WallpaperManager.FLAG_SYSTEM);
                home.recycle();
            } catch (Exception e) { ok = false; }
            final boolean fOk = ok;
            ui.post(() -> {
                if (fOk) { prefs.edit().putBoolean("wall_done", true).apply(); mode.setText("WALLPAPERS SET  +++"); }
                else fail("WALLPAPER FAILED - TRY SYS > APPLY");
                LockWall.sync(this, prefs, true);
            });
        }).start();
    }

    // =====================================================================
    // status readings
    int battery() {
        Intent b = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (b == null) return -1;
        int l = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), s = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        return l < 0 ? -1 : l * 100 / Math.max(1, s);
    }

    ActivityManager.MemoryInfo memInfo() {
        ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        return mi;
    }

    int ramFreePct() {
        ActivityManager.MemoryInfo mi = memInfo();
        return (int) (mi.availMem * 100 / Math.max(1, mi.totalMem));
    }

    int diskFreePct() {
        try {
            StatFs st = new StatFs(Environment.getDataDirectory().getPath());
            return (int) (st.getAvailableBytes() * 100 / Math.max(1, st.getTotalBytes()));
        } catch (Exception e) { return 0; }
    }

    // Network state, read live from Android.
    // 2 = online (green), 1 = connected but no working internet (amber), 0 = offline (red).
    // Needs ACCESS_NETWORK_STATE in the manifest; without it Android throws and we used to show OFFLINE.
    int netLevel() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            if (n == null) return 0;
            NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            if (nc == null || !nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return 0;
            return nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ? 2 : 1;
        } catch (Exception e) { return 0; }
    }

    String netType() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkCapabilities nc = cm.getNetworkCapabilities(cm.getActiveNetwork());
            if (nc == null) return "";
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "WIFI";
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return "CELL";
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return "ETH";
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return "VPN";
        } catch (Exception ignored) { }
        return "";
    }

    boolean online() { return netLevel() == 2; }

    // Refresh the status bar the moment Wi-Fi connects or drops, not only every 15 s.
    ConnectivityManager.NetworkCallback netCb;

    void watchNetwork() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            netCb = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network n) { ui.post(ticker); }
                @Override public void onLost(Network n) { ui.post(ticker); }
                @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities c) { ui.post(ticker); }
            };
            cm.registerDefaultNetworkCallback(netCb);
        } catch (Exception e) { netCb = null; }
    }

    @Override
    protected void onDestroy() {
        try {
            if (netCb != null) ((ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE)).unregisterNetworkCallback(netCb);
        } catch (Exception ignored) { }
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    void fail(String msg) {
        mode.setText(msg);
        mode.setTextColor(RED);
        ui.postDelayed(() -> mode.setTextColor(DIM), 4000);
    }

    final Runnable ticker = this::tick;

    void tick() {
        ui.removeCallbacks(ticker);
        try {
            int bat = battery();
            segBat.setText("BAT " + (bat < 0 ? "?" : bat + "%"));
            segBat.setTextColor(bat >= 0 && bat <= 15 ? RED : bat >= 0 && bat <= 30 ? AMBER : PH);
            ActivityManager.MemoryInfo mi = memInfo();
            int ram = (int) (mi.availMem * 100 / Math.max(1, mi.totalMem));
            segRam.setText("RAM " + ram + "%" + (narrow() ? "" : " FREE") + (mi.lowMemory ? " CHECK" : ""));
            segRam.setTextColor(mi.lowMemory || ram < 10 ? RED : ram < 20 ? AMBER : PH);
            int net = netLevel();
            String nt = netType();
            segNet.setText(net == 2 ? "NET " + (nt.isEmpty() ? "ONLINE" : nt) : net == 1 ? "NET NO INTERNET" : "NET OFFLINE");
            segNet.setTextColor(net == 2 ? PH : net == 1 ? AMBER : RED);
            segClock.setText(new SimpleDateFormat("h:mm a", Locale.US).format(new Date()));
            if (activeTab == T_HOME) refreshHome();
            if (activeTab == T_SYS) refreshSys();
        } catch (Exception ignored) { }
        ui.postDelayed(ticker, 15000);
    }
}
