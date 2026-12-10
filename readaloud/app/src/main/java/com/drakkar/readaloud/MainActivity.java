package com.drakkar.readaloud;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Read Aloud: a green terminal app that reads your books out loud.
 * Tabs: READ (book text + play controls), BOOKS (list + detail), CHAPTERS, VOICE (voice, speed, sleep timer).
 * Bottom status bar: what it is doing, speed, time left, clock.
 */
public class MainActivity extends Activity {

    static final int BG = Color.parseColor("#071207");
    static final int PH = Color.parseColor("#33ff66");
    static final int DIM = Color.parseColor("#1f9940");
    static final int BAR = Color.parseColor("#0e2a12");
    static final int AMBER = Color.parseColor("#ffb000");
    static final int RED = Color.parseColor("#ff4040");

    static final int T_READ = 0, T_BOOKS = 1, T_CHAP = 2, T_VOICE = 3;
    static final int REQ_PICK = 7;
    static final String[] MIMES = {Library.DOCX, Library.GDOC, "application/epub+zip", "text/plain", "text/html"};
    static final int[] SLEEP = {0, 15, 30, 60, -1};

    Typeface font;
    SharedPreferences prefs;
    final Handler ui = new Handler(Looper.getMainLooper());
    SpeechService svc;
    boolean booted = false;

    // layout
    int activeTab = T_READ;
    TextView[] tabs = new TextView[4];
    TextView mode, segState, segRate, segLeft, segClock;
    FrameLayout body;
    View readView, booksView, chapView, voiceView;

    // READ
    ListView paraList; ParaAdapter paraAdapter; View readEmpty; TextView playBtn;
    long userScroll = 0; int shownCur = -1; String shownBook = null;
    // What the lists show. Changed only together with notifyDataSetChanged, so lists never see data change under them.
    Library.Text viewBook; int viewCur = 0;
    // BOOKS
    ListView bookList; BookAdapter bookAdapter; TextView bookInfo; TextView removeBtn, resyncBtn, listenBtn;
    final List<Library.Book> books = new ArrayList<>(); int bookSel = 0; boolean removeArmed = false;
    // CHAPTERS
    ListView chapList; ChapAdapter chapAdapter;
    // VOICE
    ListView voiceList; VoiceAdapter voiceAdapter; TextView rateVal, pitchVal, sleepBtn, sizeVal, screenBtn, verLine;
    final List<Voice> voices = new ArrayList<>();

    // status line
    String note = null; int noteLevel = 0; long noteUntil = 0;
    boolean busy = false;  // importing
    int seen = -1, spin = 0;

    // update
    Updater.Release update; int updatePct = -1; boolean updateAsked = false, pendingInstall = false, updateChecking = false;
    String updateState = "CHECKING FOR UPDATE...";
    long lastCheck = 0;

    // =====================================================================
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("ui", MODE_PRIVATE);
        try { font = Typeface.createFromAsset(getAssets(), "vt323.ttf"); } catch (Exception e) { font = Typeface.MONOSPACE; }
        getWindow().setNavigationBarColor(BG);
        getWindow().setStatusBarColor(BG);
        buildUi();
        hideStatusBar();
        checkUpdate();
        handleView(getIntent());
        ui.post(tick);
    }

    final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName n, IBinder s) {
            svc = ((SpeechService.Local) s).get();
            seen = -1;
            refreshAll();
        }
        @Override public void onServiceDisconnected(ComponentName n) { svc = null; }
    };

    @Override protected void onStart() {
        super.onStart();
        bindService(new Intent(this, SpeechService.class), conn, BIND_AUTO_CREATE);
    }

    @Override protected void onStop() {
        super.onStop();
        try { unbindService(conn); } catch (Exception ignored) { }
        svc = null;
    }

    @Override protected void onResume() {
        super.onResume();
        hideStatusBar();
        if (pendingInstall && getPackageManager().canRequestPackageInstalls()) { pendingInstall = false; startInstall(); }
        if (System.currentTimeMillis() - lastCheck > 6 * 3600_000L) checkUpdate();
        loadBooks();
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); handleView(i); }

    @Override public void onBackPressed() {
        if (activeTab != T_READ) showTab(T_READ);
        else moveTaskToBack(true); // keep reading in the background
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        int keep = activeTab;
        buildUi();
        showTab(keep);
        seen = -1;
    }

    @Override protected void onDestroy() { ui.removeCallbacksAndMessages(null); super.onDestroy(); }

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
    boolean wide() { return getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE; }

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
        TextView t = label(s, 24, PH);
        t.setTypeface(font, Typeface.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setPadding(dp(10), dp(10), dp(10), dp(10));
        t.setBackground(box(BG, PH));
        t.setOnClickListener(l);
        return t;
    }

    LinearLayout.LayoutParams weight(float w) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, w);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        return lp;
    }

    LinearLayout.LayoutParams full() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(5), 0, dp(5));
        return lp;
    }

    TextView seg(LinearLayout parent, float w) {
        TextView t = label("", 20, PH);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setPadding(dp(6), dp(4), dp(6), dp(4));
        GradientDrawable g = new GradientDrawable();
        g.setColor(BAR); g.setStroke(dp(1), PH);
        t.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, w);
        lp.setMargins(dp(3), 0, dp(3), 0);
        parent.addView(t, lp);
        return t;
    }

    ListView makeList() {
        ListView l = new ListView(this);
        l.setDivider(null);
        l.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        l.setCacheColorHint(Color.TRANSPARENT);
        l.setVerticalScrollBarEnabled(true);
        return l;
    }

    /** One list row. Selected rows are drawn inverted (black on green), Pip-Boy style. */
    TextView row(View convert, String text, boolean sel, int sp, boolean bold) {
        TextView t = convert instanceof TextView ? (TextView) convert : label("", sp, PH);
        t.setText(text);
        t.setTextSize(sp);
        t.setTypeface(font, bold ? Typeface.BOLD : Typeface.NORMAL);
        t.setPadding(dp(10), dp(6), dp(10), dp(6));
        t.setTextColor(sel ? BG : PH);
        t.setBackgroundColor(sel ? PH : Color.TRANSPARENT);
        return t;
    }

    void flash(String msg, int level) { note = msg; noteLevel = level; noteUntil = System.currentTimeMillis() + 6000; drawMode(); }

    /** Scanline overlay over the whole screen. Touches pass through. */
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
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(14), dp(12), dp(14), dp(8));

        LinearLayout tabBar = new LinearLayout(this);
        String[] names = {"READ", "BOOKS", "CHAPTERS", "VOICE"};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            TextView t = label(names[i], 30, DIM);
            t.setTypeface(font, Typeface.BOLD);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(6), dp(2), dp(6), dp(2));
            t.setOnClickListener(v -> showTab(idx));
            tabBar.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
            tabs[i] = t;
        }
        root.addView(tabBar);
        View rule = new View(this);
        rule.setBackgroundColor(PH);
        root.addView(rule, new LinearLayout.LayoutParams(-1, dp(2)));

        mode = label("", 21, PH);
        mode.setGravity(Gravity.CENTER);
        mode.setSingleLine(true);
        mode.setPadding(0, dp(4), 0, dp(4));
        mode.setOnClickListener(v -> modeTapped());
        root.addView(mode);

        body = new FrameLayout(this);
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout status = new LinearLayout(this);
        status.setPadding(0, dp(6), 0, 0);
        segState = seg(status, 2.2f); segRate = seg(status, 0.7f); segLeft = seg(status, 1.4f); segClock = seg(status, 0.8f);
        root.addView(status);

        readView = buildRead(); booksView = buildBooks(); chapView = buildChapters(); voiceView = buildVoice();
        body.addView(readView); body.addView(booksView); body.addView(chapView); body.addView(voiceView);

        frame.addView(root);
        frame.addView(new Scanlines(this), new FrameLayout.LayoutParams(-1, -1));
        if (!booted) frame.addView(bootScreen(), new FrameLayout.LayoutParams(-1, -1));
        setContentView(frame);
        shownCur = -1; shownBook = null;
        showTab(activeTab);
    }

    View bootScreen() {
        booted = true;
        TextView t = label("", 26, PH);
        t.setBackgroundColor(BG);
        t.setPadding(dp(30), dp(40), dp(30), dp(30));
        String[] lines = {"READ ALOUD  BUILD " + Updater.installedBuild(this), "", "> VOICE MODULE ........ OK",
                "> BOOK STORAGE ........ OK", "> AUDIO LINK .......... OK", "", "> READY, DRAKKAR_"};
        for (int i = 0; i < lines.length; i++) {
            final int n = i;
            ui.postDelayed(() -> t.append(lines[n] + "\n"), 110L * i);
        }
        t.setOnClickListener(v -> ((ViewGroup) v.getParent()).removeView(v));
        ui.postDelayed(() -> { if (t.getParent() != null) ((ViewGroup) t.getParent()).removeView(t); }, 110L * lines.length + 400);
        return t;
    }

    void showTab(int i) {
        activeTab = i;
        for (int k = 0; k < 4; k++) {
            boolean on = k == i;
            tabs[k].setBackground(on ? box(BG, PH) : null);
            tabs[k].setTextColor(on ? PH : DIM);
        }
        readView.setVisibility(i == T_READ ? View.VISIBLE : View.GONE);
        booksView.setVisibility(i == T_BOOKS ? View.VISIBLE : View.GONE);
        chapView.setVisibility(i == T_CHAP ? View.VISIBLE : View.GONE);
        voiceView.setVisibility(i == T_VOICE ? View.VISIBLE : View.GONE);
        if (i == T_BOOKS) loadBooks();
        if (i == T_VOICE) refreshVoice();
        if (i == T_CHAP) refreshChapters(true);
        if (i == T_READ) { shownCur = -1; refreshRead(true); }
        drawMode();
    }

    // =====================================================================
    // READ tab
    View buildRead() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);

        FrameLayout area = new FrameLayout(this);
        paraList = makeList();
        paraAdapter = new ParaAdapter();
        paraList.setAdapter(paraAdapter);
        paraList.setOnItemClickListener((p, view, pos, id) -> { if (svc != null && svc.book == viewBook) { svc.jump(pos); userScroll = 0; seen = -1; } });
        paraList.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView l, int s) { if (s == SCROLL_STATE_TOUCH_SCROLL) userScroll = System.currentTimeMillis(); }
            @Override public void onScroll(AbsListView l, int a, int b, int c) { }
        });
        area.addView(paraList);

        LinearLayout empty = new LinearLayout(this);
        empty.setOrientation(LinearLayout.VERTICAL);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(20), dp(20), dp(20), dp(20));
        TextView hint = label("NO BOOK OPEN\n\nAdd your LISTEN copies from Google Drive,\nthen tap PLAY.", 26, PH);
        hint.setGravity(Gravity.CENTER);
        empty.addView(hint);
        TextView add = button("ADD FROM DRIVE", x -> pickBooks());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(20);
        empty.addView(add, lp);
        readEmpty = empty;
        area.addView(empty);
        v.addView(area, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout ctl = new LinearLayout(this);
        ctl.setPadding(0, dp(4), 0, 0);
        ctl.addView(button("<<", x -> { if (svc != null) { svc.back(); userScroll = 0; } }), weight(1f));
        ctl.addView(button("-", x -> { if (svc != null) svc.setRate(svc.rate - 0.1f); }), weight(0.7f));
        playBtn = button("PLAY", x -> togglePlay());
        playBtn.setTextSize(28);
        ctl.addView(playBtn, weight(1.8f));
        ctl.addView(button("+", x -> { if (svc != null) svc.setRate(svc.rate + 0.1f); }), weight(0.7f));
        ctl.addView(button(">>", x -> { if (svc != null) { svc.forward(); userScroll = 0; } }), weight(1f));
        v.addView(ctl);
        return v;
    }

    void togglePlay() {
        if (svc == null) { flash("STARTING...", 1); return; }
        if (svc.book == null) { showTab(T_BOOKS); flash("PICK A BOOK FIRST", 1); return; }
        if (!svc.playing) askNotifications();
        userScroll = 0;
        svc.toggle();
        seen = -1;
    }

    void askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("asked_notes", false)
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            prefs.edit().putBoolean("asked_notes", true).apply();
            // Lets the play / pause card show on the lock screen. Reading works either way.
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 3);
        }
    }

    class ParaAdapter extends BaseAdapter {
        @Override public int getCount() { return viewBook == null ? 0 : viewBook.paras.length; }
        @Override public Object getItem(int p) { return viewBook.paras[p]; }
        @Override public long getItemId(int p) { return p; }
        @Override public View getView(int p, View c, ViewGroup parent) {
            Library.Text b = viewBook;
            int size = prefs.getInt("size", 24);
            boolean head = b.head[p];
            TextView t = row(c, b.paras[p], p == viewCur, head ? size + 6 : size, head);
            t.setPadding(dp(12), dp(head ? 16 : 6), dp(12), dp(6));
            t.setSingleLine(false);
            return t;
        }
    }

    void refreshRead(boolean scroll) {
        boolean has = svc != null && svc.book != null;
        readEmpty.setVisibility(has ? View.GONE : View.VISIBLE);
        paraList.setVisibility(has ? View.VISIBLE : View.GONE);
        playBtn.setText(svc != null && svc.playing ? "PAUSE" : "PLAY");
        playBtn.setBackground(svc != null && svc.playing ? box(BAR, PH) : box(BG, PH));
        if (!has) { viewBook = null; paraAdapter.notifyDataSetChanged(); return; }
        String id = svc.book.id;
        boolean newBook = !id.equals(shownBook) || viewBook != svc.book;
        if (newBook || svc.cur != shownCur) {
            viewBook = svc.book;
            viewCur = svc.cur;
            paraAdapter.notifyDataSetChanged();
            boolean follow = scroll || newBook || (System.currentTimeMillis() - userScroll > 6000);
            if (follow) {
                final int target = svc.cur;
                paraList.post(() -> paraList.setSelectionFromTop(target, Math.max(0, paraList.getHeight() / 4)));
            }
            shownBook = id;
            shownCur = svc.cur;
        }
        boolean keepOn = prefs.getBoolean("screen_on", false) && svc.playing;
        if (keepOn) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    // =====================================================================
    // BOOKS tab
    View buildBooks() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(wide() ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);

        bookList = makeList();
        bookAdapter = new BookAdapter();
        bookList.setAdapter(bookAdapter);
        bookList.setOnItemClickListener((p, view, pos, id) -> {
            if (pos == bookSel) listen(); // second tap on the same book: start it
            else { bookSel = pos; removeArmed = false; bookAdapter.notifyDataSetChanged(); showBookDetail(); }
        });

        LinearLayout detail = new LinearLayout(this);
        detail.setOrientation(LinearLayout.VERTICAL);
        detail.setPadding(dp(12), dp(10), dp(12), dp(10));
        detail.setBackground(box(BG, DIM));
        bookInfo = label("", 22, PH);
        ScrollView infoScroll = new ScrollView(this);
        infoScroll.addView(bookInfo);
        detail.addView(infoScroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        listenBtn = button("LISTEN", x -> listen());
        detail.addView(listenBtn, full());
        LinearLayout r2 = new LinearLayout(this);
        resyncBtn = button("RE-SYNC", x -> resync());
        removeBtn = button("REMOVE", x -> removeBook());
        r2.addView(resyncBtn, weight(1f));
        r2.addView(removeBtn, weight(1f));
        detail.addView(r2);
        detail.addView(button("ADD FROM DRIVE", x -> pickBooks()), full());

        if (wide()) {
            LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(0, -1, 1.2f);
            a.setMargins(0, 0, dp(8), 0);
            v.addView(bookList, a);
            v.addView(detail, new LinearLayout.LayoutParams(0, -1, 1f));
        } else {
            v.addView(bookList, new LinearLayout.LayoutParams(-1, 0, 1f));
            v.addView(detail, new LinearLayout.LayoutParams(-1, 0, 1.1f));
        }
        return v;
    }

    class BookAdapter extends BaseAdapter {
        @Override public int getCount() { return books.size(); }
        @Override public Object getItem(int p) { return books.get(p); }
        @Override public long getItemId(int p) { return p; }
        @Override public View getView(int p, View c, ViewGroup parent) {
            Library.Book b = books.get(p);
            int pct = (int) (100L * Library.pos(MainActivity.this, b.id) / Math.max(1, b.paras));
            boolean open = svc != null && svc.book != null && svc.book.id.equals(b.id);
            TextView t = row(c, (open ? "> " : "  ") + b.name.toUpperCase(Locale.US) + "   " + pct + "%", p == bookSel, 24, false);
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            return t;
        }
    }

    void loadBooks() {
        books.clear();
        books.addAll(Library.list(this));
        // most recently heard first
        java.util.Collections.sort(books, (a, b) -> Long.compare(
                Math.max(Library.lastAt(this, b.id), b.added), Math.max(Library.lastAt(this, a.id), a.added)));
        if (bookSel >= books.size()) bookSel = Math.max(0, books.size() - 1);
        if (bookAdapter != null) { bookAdapter.notifyDataSetChanged(); showBookDetail(); }
    }

    void showBookDetail() {
        boolean has = !books.isEmpty();
        listenBtn.setVisibility(has ? View.VISIBLE : View.GONE);
        resyncBtn.setVisibility(has ? View.VISIBLE : View.GONE);
        removeBtn.setVisibility(has ? View.VISIBLE : View.GONE);
        if (!has) {
            bookInfo.setText("NO BOOKS YET.\n\nTap ADD FROM DRIVE.\nIn the file picker, open the menu and pick Drive,"
                    + " then pick your LISTEN copies (.docx).\nYou can pick all three at once.\n\nAlso reads .epub, .txt and Google Docs.");
            return;
        }
        Library.Book b = books.get(bookSel);
        int pos = Library.pos(this, b.id);
        float r = svc != null ? svc.rate : 1f;
        long wordsLeft = b.words * Math.max(0, b.paras - pos) / Math.max(1, b.paras);
        bookInfo.setText(b.name.toUpperCase(Locale.US) + "\n\n"
                + "PROGRESS   " + (100L * pos / Math.max(1, b.paras)) + "%  (" + (pos + 1) + "/" + b.paras + ")\n"
                + "CHAPTERS   " + b.chapters + "\n"
                + "LENGTH     " + dur(b.words, r) + " AT " + String.format(Locale.US, "%.1fx", r) + "\n"
                + "LEFT       " + dur(wordsLeft, r) + "\n"
                + "SOURCE     " + (b.src != null && b.src.contains("google") ? "GOOGLE DRIVE" : "THIS TABLET") + "\n\n"
                + "Tap LISTEN (or tap the book again) to start.\nRE-SYNC pulls a fresh copy and keeps your place.");
        removeBtn.setText(removeArmed ? "SURE?" : "REMOVE");
        removeBtn.setTextColor(removeArmed ? RED : PH);
        removeBtn.setBackground(box(BG, removeArmed ? RED : PH));
    }

    static String dur(long words, float rate) {
        long m = Math.round(words / (165.0 * Math.max(0.5f, rate)));
        return m >= 60 ? (m / 60) + "H " + String.format(Locale.US, "%02d", m % 60) + "M" : m + "M";
    }

    void listen() {
        if (books.isEmpty() || svc == null) return;
        Library.Book b = books.get(bookSel);
        if (svc.book == null || !svc.book.id.equals(b.id)) {
            if (!svc.open(b.id)) { flash("COULD NOT OPEN BOOK - TRY RE-SYNC", 2); return; }
        }
        showTab(T_READ);
        if (!svc.playing) togglePlay();
    }

    void removeBook() {
        if (books.isEmpty()) return;
        if (!removeArmed) {
            removeArmed = true;
            showBookDetail();
            ui.postDelayed(() -> { removeArmed = false; if (removeBtn != null) showBookDetail(); }, 3000);
            return;
        }
        removeArmed = false;
        Library.Book b = books.get(bookSel);
        if (svc != null) svc.close(b.id);
        Library.remove(this, b.id);
        flash("REMOVED " + b.name.toUpperCase(Locale.US), 0);
        loadBooks();
    }

    void resync() {
        if (books.isEmpty()) return;
        Library.Book b = books.get(bookSel);
        if (b.src == null) { flash("NO SOURCE SAVED - USE ADD FROM DRIVE", 1); return; }
        List<Uri> one = new ArrayList<>();
        one.add(Uri.parse(b.src));
        importAsync(one, false);
    }

    void pickBooks() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, MIMES);
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { startActivityForResult(i, REQ_PICK); }
        catch (Exception e) { flash("FILE PICKER NOT AVAILABLE", 2); }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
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
        importAsync(uris, true);
    }

    void handleView(Intent i) {
        if (i != null && Intent.ACTION_VIEW.equals(i.getAction()) && i.getData() != null) {
            List<Uri> one = new ArrayList<>();
            one.add(i.getData());
            importAsync(one, true);
        }
    }

    void importAsync(List<Uri> uris, boolean openFirst) {
        if (uris.isEmpty()) return;
        busy = true;
        new Thread(() -> {
            int ok = 0, n = 0;
            String err = null, first = null;
            for (Uri u : uris) {
                n++;
                final String msg = (uris.size() > 1 ? "ADDING " + n + "/" + uris.size() : "DOWNLOADING") + " - KEEP WIFI ON";
                ui.post(() -> { note = msg; noteLevel = 1; noteUntil = Long.MAX_VALUE; drawMode(); });
                try {
                    Library.Book b = Library.importUri(this, u);
                    if (first == null) first = b.id;
                    ok++;
                } catch (DocParser.BadFile e) {
                    err = e.getMessage();
                } catch (SecurityException e) {
                    err = "NO ACCESS TO FILE - ADD IT AGAIN";
                } catch (Exception e) {
                    err = "DOWNLOAD FAILED - CHECK WIFI";
                }
            }
            final int fOk = ok;
            final String fErr = err, fFirst = first;
            ui.post(() -> {
                busy = false;
                loadBooks();
                if (fFirst != null && svc != null) {
                    boolean isOpen = svc.book != null && svc.book.id.equals(fFirst);
                    if (isOpen) { svc.open(fFirst); shownBook = null; } // reload the fresh text, same place
                    else if (openFirst && !svc.playing) { svc.open(fFirst); showTab(T_READ); }
                }
                if (fErr != null) flash((fOk > 0 ? "ADDED " + fOk + ", " : "") + fErr, 2);
                else flash(fOk == 1 ? "BOOK READY  +++" : "ADDED " + fOk + " BOOKS  +++", 0);
            });
        }).start();
    }

    // =====================================================================
    // CHAPTERS tab
    View buildChapters() {
        chapList = makeList();
        chapAdapter = new ChapAdapter();
        chapList.setAdapter(chapAdapter);
        chapList.setOnItemClickListener((p, view, pos, id) -> {
            if (svc == null || svc.book == null || svc.book != chapBook || pos >= chapBook.chapters.length) return;
            svc.jump(svc.book.chapters[pos]);
            userScroll = 0;
            showTab(T_READ);
        });
        return chapList;
    }

    class ChapAdapter extends BaseAdapter {
        @Override public int getCount() { return chapBook == null ? 0 : chapBook.chapters.length; }
        @Override public Object getItem(int p) { return p; }
        @Override public long getItemId(int p) { return p; }
        @Override public View getView(int p, View c, ViewGroup parent) {
            Library.Text b = chapBook;
            String title = b.paras[b.chapters[p]];
            if (title.length() > 70) title = title.substring(0, 70) + "...";
            TextView t = row(c, String.format(Locale.US, "%02d  ", p + 1) + title.toUpperCase(Locale.US), p == b.chapterOf(chapCur), 24, false);
            t.setSingleLine(true);
            return t;
        }
    }

    int shownChap = -2;
    Library.Text chapBook; int chapCur = 0;

    void refreshChapters(boolean scroll) {
        if (svc != null) { chapBook = svc.book; chapCur = svc.cur; }
        chapAdapter.notifyDataSetChanged();
        if (svc == null || svc.book == null) return;
        int c = svc.book.chapterOf(svc.cur);
        if (scroll || c != shownChap) {
            shownChap = c;
            if (c >= 0) chapList.post(() -> chapList.setSelectionFromTop(c, chapList.getHeight() / 3));
        }
    }

    // =====================================================================
    // VOICE tab
    View buildVoice() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(wide() ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.addView(label("VOICES ON THIS TABLET", 22, DIM));
        voiceList = makeList();
        voiceAdapter = new VoiceAdapter();
        voiceList.setAdapter(voiceAdapter);
        voiceList.setOnItemClickListener((p, view, pos, id) -> {
            if (svc == null || pos >= voices.size()) return;
            svc.setVoice(voices.get(pos));
            voiceAdapter.notifyDataSetChanged();
            if (!svc.playing) svc.testVoice();
        });
        left.addView(voiceList, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(12), dp(8), dp(12), dp(8));

        rateVal = stepper(panel, "SPEED", x -> { if (svc != null) svc.setRate(svc.rate - 0.1f); }, x -> { if (svc != null) svc.setRate(svc.rate + 0.1f); });
        pitchVal = stepper(panel, "PITCH", x -> { if (svc != null) svc.setPitch(svc.pitch - 0.1f); }, x -> { if (svc != null) svc.setPitch(svc.pitch + 0.1f); });
        sizeVal = stepper(panel, "TEXT", x -> setSize(-2), x -> setSize(2));

        LinearLayout sl = new LinearLayout(this);
        sl.setGravity(Gravity.CENTER_VERTICAL);
        sl.addView(label("SLEEP", 24, PH), weight(0.8f));
        sleepBtn = button("OFF", x -> cycleSleep());
        sl.addView(sleepBtn, weight(1.6f));
        panel.addView(sl);

        LinearLayout sc = new LinearLayout(this);
        sc.setGravity(Gravity.CENTER_VERTICAL);
        sc.addView(label("SCREEN", 24, PH), weight(0.8f));
        screenBtn = button("", x -> { prefs.edit().putBoolean("screen_on", !prefs.getBoolean("screen_on", false)).apply(); refreshVoice(); refreshRead(false); });
        sc.addView(screenBtn, weight(1.6f));
        panel.addView(sc);

        panel.addView(button("TEST VOICE", x -> { if (svc != null) { if (svc.playing) flash("PAUSE FIRST TO TEST", 1); else svc.testVoice(); } }), full());
        panel.addView(button("GET MORE VOICES", x -> moreVoices()), full());
        panel.addView(button("CHECK FOR UPDATE", x -> { updateAsked = false; checkUpdate(); }), full());
        verLine = label("", 20, DIM);
        panel.addView(verLine);
        TextView tip = label("Reading keeps going with the screen off.\nUse the card in the pull-down shade or headphone buttons to pause.", 19, DIM);
        tip.setPadding(0, dp(8), 0, 0);
        panel.addView(tip);

        ScrollView ps = new ScrollView(this);
        ps.addView(panel);
        if (wide()) {
            v.addView(left, new LinearLayout.LayoutParams(0, -1, 1f));
            v.addView(ps, new LinearLayout.LayoutParams(0, -1, 1f));
        } else {
            v.addView(left, new LinearLayout.LayoutParams(-1, 0, 0.8f));
            v.addView(ps, new LinearLayout.LayoutParams(-1, 0, 1.2f));
        }
        return v;
    }

    TextView stepper(LinearLayout parent, String name, View.OnClickListener minus, View.OnClickListener plus) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.addView(label(name, 24, PH), weight(0.8f));
        r.addView(button("-", minus), weight(0.5f));
        TextView val = label("", 26, PH);
        val.setGravity(Gravity.CENTER);
        r.addView(val, weight(0.6f));
        r.addView(button("+", plus), weight(0.5f));
        parent.addView(r);
        return val;
    }

    void setSize(int d) {
        int s = Math.max(16, Math.min(44, prefs.getInt("size", 24) + d));
        prefs.edit().putInt("size", s).apply();
        refreshVoice();
        paraAdapter.notifyDataSetChanged();
    }

    void cycleSleep() {
        if (svc == null) return;
        int i = 0;
        for (int k = 0; k < SLEEP.length; k++) if (SLEEP[k] == svc.sleepMode) i = k;
        svc.setSleep(SLEEP[(i + 1) % SLEEP.length]);
        refreshVoice();
    }

    static String sleepName(int m) { return m == 0 ? "OFF" : m == -1 ? "END OF CHAPTER" : m + " MIN"; }

    void moreVoices() {
        try { startActivity(new Intent("com.android.settings.TTS_SETTINGS")); return; } catch (Exception ignored) { }
        try { startActivity(new Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)); } catch (Exception e) { flash("NOT AVAILABLE ON THIS TABLET", 1); }
    }

    void getEngine() {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.tts"))); }
        catch (Exception e) {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=com.google.android.tts"))); }
            catch (Exception ignored) { }
        }
    }

    class VoiceAdapter extends BaseAdapter {
        @Override public int getCount() { return voices.size(); }
        @Override public Object getItem(int p) { return voices.get(p); }
        @Override public long getItemId(int p) { return p; }
        @Override public View getView(int p, View c, ViewGroup parent) {
            Voice v = voices.get(p);
            Voice cur = svc != null ? svc.chosenVoice() : null;
            boolean sel = cur != null && cur.getName().equals(v.getName());
            String name = v.getLocale().getDisplayName(Locale.US).toUpperCase(Locale.US) + "  " + shortName(v.getName())
                    + (v.isNetworkConnectionRequired() ? "  [NEEDS WIFI]" : "");
            TextView t = row(c, name, sel, 21, false);
            t.setSingleLine(true);
            if (!sel && v.isNetworkConnectionRequired()) t.setTextColor(AMBER);
            return t;
        }
    }

    static String shortName(String n) {
        // "en-us-x-iol-local" -> "IOL"
        String[] p = n.split("-");
        for (int i = 0; i < p.length - 1; i++) if (p[i].equals("x")) return p[i + 1].toUpperCase(Locale.US);
        return n.toUpperCase(Locale.US);
    }

    void refreshVoice() {
        if (rateVal == null) return;
        float r = svc != null ? svc.rate : 1f, p = svc != null ? svc.pitch : 1f;
        rateVal.setText(String.format(Locale.US, "%.1fx", r));
        pitchVal.setText(String.format(Locale.US, "%.1f", p));
        sizeVal.setText(String.valueOf(prefs.getInt("size", 24)));
        sleepBtn.setText(sleepName(svc != null ? svc.sleepMode : 0));
        boolean on = prefs.getBoolean("screen_on", false);
        screenBtn.setText(on ? "STAYS ON WHILE READING" : "CAN TURN OFF");
        verLine.setText("BUILD " + Updater.installedBuild(this) + "  //  " + updateState);
        verLine.setTextColor(update != null ? AMBER : DIM);
        if (svc != null && svc.engine == 1 && voices.isEmpty()) voices.addAll(svc.voices());
        voiceAdapter.notifyDataSetChanged();
    }

    // =====================================================================
    // status line + status bar
    void modeTapped() {
        if (svc != null && svc.engine < 0) { getEngine(); return; }
        if (update != null && updatePct < 0) offerUpdate(true);
    }

    void drawMode() {
        if (mode == null) return;
        long now = System.currentTimeMillis();
        String t; int c;
        if (note != null && now < noteUntil) { t = note; c = noteLevel == 2 ? RED : noteLevel == 1 ? AMBER : PH; }
        else if (updatePct >= 0) { t = "DOWNLOADING UPDATE " + updatePct + "%"; c = AMBER; }
        else if (svc != null && svc.engine < 0) { t = "NO VOICE ENGINE - TAP HERE TO GET ONE"; c = RED; }
        else if (svc != null && svc.message != null) { t = svc.message; c = svc.messageLevel == 2 ? RED : svc.messageLevel == 1 ? AMBER : PH; }
        else if (update != null) { t = "UPDATE READY (BUILD " + update.build + ") - TAP HERE TO INSTALL"; c = AMBER; }
        else if (svc == null || svc.engine == 0) { t = "STARTING VOICE ENGINE..."; c = AMBER; }
        else if (svc.book != null) { t = svc.book.name.toUpperCase(Locale.US); c = PH; }
        else { t = "NO BOOK OPEN"; c = DIM; }
        mode.setText(t);
        mode.setTextColor(c);
    }

    void drawStatus() {
        String[] sp = {"|", "/", "-", "\\"};
        String st; int c = PH;
        if (busy) { st = sp[spin % 4] + " WORKING..."; c = AMBER; }
        else if (svc == null || svc.engine == 0) { st = sp[spin % 4] + " STARTING"; c = AMBER; }
        else if (svc.engine < 0) { st = "NO VOICE"; c = RED; }
        else if (svc.book == null) { st = "STANDBY"; c = DIM; }
        else {
            int ch = svc.book.chapterOf(svc.cur);
            String where = (svc.cur + 1) + "/" + svc.book.paras.length + (ch >= 0 ? "  CH " + (ch + 1) : "");
            st = svc.playing ? sp[spin % 4] + " READING " + where : "PAUSED " + where;
            if (svc.messageLevel == 2 && svc.message != null) c = RED;
        }
        spin++;
        segState.setText(st); segState.setTextColor(c);
        segRate.setText(String.format(Locale.US, "%.1fx", svc != null ? svc.rate : 1f));
        if (svc != null && svc.book != null) {
            Library.Text b = svc.book;
            String left = (100L * svc.cur / Math.max(1, b.paras.length)) + "% " + dur(b.wordsFrom[svc.cur], svc.rate) + " LEFT";
            if (svc.playing && svc.sleepAt > 0) {
                long m = Math.max(0, (svc.sleepAt - System.currentTimeMillis()) / 60000 + 1);
                left = "SLEEP IN " + m + "M";
            }
            segLeft.setText(left);
        } else segLeft.setText("--:--");
        segLeft.setTextColor(PH);
        int bat = battery();
        segClock.setText(new SimpleDateFormat("h:mm", Locale.US).format(new Date()) + (bat >= 0 && bat <= 15 ? " BAT" + bat : ""));
        segClock.setTextColor(bat >= 0 && bat <= 15 ? RED : PH);
    }

    int battery() {
        try {
            Intent b = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (b == null) return -1;
            return b.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / Math.max(1, b.getIntExtra(BatteryManager.EXTRA_SCALE, 100));
        } catch (Exception e) { return -1; }
    }

    void refreshAll() {
        if (svc == null) return;
        seen = svc.changes;
        refreshRead(false);
        if (activeTab == T_CHAP) refreshChapters(false);
        if (activeTab == T_VOICE) refreshVoice();
        if (activeTab == T_BOOKS) { bookAdapter.notifyDataSetChanged(); showBookDetail(); }
        drawMode();
    }

    final Runnable tick = new Runnable() {
        int n = 0;
        @Override public void run() {
            if (svc != null && svc.changes != seen) refreshAll();
            drawStatus();
            if (n++ % 2 == 0) drawMode();
            ui.postDelayed(this, 500);
        }
    };

    // =====================================================================
    // self-update (checks GitHub each time the app opens)
    void checkUpdate() {
        if (updateChecking) return;
        updateChecking = true;
        lastCheck = System.currentTimeMillis();
        updateState = "CHECKING FOR UPDATE...";
        new Thread(() -> {
            Updater.Release r = null; String state;
            try {
                r = Updater.newest();
                int mine = Updater.installedBuild(this);
                if (r != null && r.build > mine) state = "UPDATE READY: BUILD " + r.build;
                else { state = "UP TO DATE"; r = null; }
            } catch (Exception e) {
                state = "UPDATE CHECK FAILED (OFFLINE?)";
            }
            final Updater.Release fr = r; final String fs = state;
            ui.post(() -> {
                updateChecking = false;
                update = fr;
                updateState = fs;
                refreshVoice();
                drawMode();
                if (fr != null && !updateAsked) offerUpdate(false);
            });
        }).start();
    }

    void offerUpdate(boolean force) {
        if (update == null || isFinishing()) return;
        if (updateAsked && !force) return;
        updateAsked = true;
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Update ready")
                .setMessage("Read Aloud build " + update.build + " is out. You have build " + Updater.installedBuild(this)
                        + ".\n\nInstall it now? Your books and place stay.")
                .setPositiveButton("INSTALL", (d, w) -> startInstall())
                .setNegativeButton("LATER", null)
                .show();
    }

    void startInstall() {
        if (update == null) return;
        if (!getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("One-time OK")
                    .setMessage("Android asks once if Read Aloud may install its own updates.\n\nTap OPEN, switch on \"Allow from this source\", then press Back.")
                    .setPositiveButton("OPEN", (d, w) -> {
                        pendingInstall = true;
                        try {
                            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
                        } catch (Exception e) { openReleasePage(); }
                    })
                    .setNegativeButton("LATER", null)
                    .show();
            return;
        }
        if (svc != null && svc.playing) svc.pause(null);
        final Updater.Release r = update;
        updatePct = 0;
        drawMode();
        new Thread(() -> {
            try {
                Updater.install(this, r, pct -> ui.post(() -> { updatePct = Math.max(0, pct); drawMode(); }));
                ui.post(() -> { updatePct = -1; flash("TAP INSTALL ON ANDROID'S SCREEN", 1); });
            } catch (Exception e) {
                ui.post(() -> { updatePct = -1; flash("UPDATE DOWNLOAD FAILED - TAP TO OPEN PAGE", 2); openReleasePage(); });
            }
        }).start();
    }

    void openReleasePage() {
        String url = update != null && update.page != null ? update.page : Updater.RELEASES;
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception ignored) { }
    }
}
