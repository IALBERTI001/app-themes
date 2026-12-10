package com.drakkar.termhome;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Green terminal cover shown over Android's lock screen.
 * It is only a cover: swipe up asks Android to dismiss the keyguard, which shows the
 * normal PIN / pattern / swipe. Nothing here unlocks the tablet by itself.
 * Media buttons send standard media keys, so they control whatever is playing
 * (Read Aloud) without any extra permission.
 */
public class LockActivity extends Activity {
    static final int BG = Color.parseColor("#041206");
    static final int PH = Color.parseColor("#33ff66");
    static final int DIM = Color.parseColor("#1f9940");
    static final int FAINT = Color.parseColor("#0f4d20");
    static final int AMBER = Color.parseColor("#ffb000");
    static final int RED = Color.parseColor("#ff4040");

    static boolean enabled(SharedPreferences p) { return p.getBoolean("lock_overlay", true); }

    /** Called when the screen goes off: put the cover up so it is there when the screen comes back on. */
    static void show(Context c) {
        try {
            Intent i = new Intent(c, LockActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
            c.startActivity(i);
        } catch (Exception ignored) { }
    }

    final Handler ui = new Handler(Looper.getMainLooper());
    Typeface font;
    TextView clock, date, status, audio, playBtn;
    float downY = -1;
    boolean dismissing = false;

    int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true);
        else getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        try { font = Typeface.createFromAsset(getAssets(), "vt323.ttf"); } catch (Exception e) { font = Typeface.MONOSPACE; }
        build();
        // Unlocked some other way (fingerprint, face, smart lock): close the cover.
        unlocked = new android.content.BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) { finish(); }
        };
        try { registerReceiver(unlocked, new IntentFilter(Intent.ACTION_USER_PRESENT)); } catch (Exception e) { unlocked = null; }
    }

    android.content.BroadcastReceiver unlocked;

    @Override
    protected void onDestroy() {
        try { if (unlocked != null) unregisterReceiver(unlocked); } catch (Exception ignored) { }
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        build();
        tick();
    }

    @Override
    protected void onResume() {
        super.onResume();
        KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        // Only a cover for the lock screen. If the tablet is already unlocked, get out of the way.
        if (km == null || !km.isKeyguardLocked()) { finish(); return; }
        dismissing = false;
        hideBars();
        tick();
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacksAndMessages(null);
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Left the screen (unlocked, or another app took over): don't come back from recents.
        KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        if (km == null || !km.isKeyguardLocked()) finish();
    }

    @Override
    public void onBackPressed() { /* stays up; swipe up to unlock */ }

    void hideBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        }
    }

    TextView label(String s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color); t.setTypeface(font);
        t.setIncludeFontPadding(false);
        return t;
    }

    TextView button(String s, View.OnClickListener l) {
        TextView t = label(s, 30, PH);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(18), dp(10), dp(18), dp(10));
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.argb(60, 51, 255, 102));
        g.setStroke(dp(2), DIM);
        t.setBackground(g);
        t.setOnClickListener(l);
        return t;
    }

    class Scanlines extends View {
        final Paint p = new Paint();
        Scanlines(Context c) { super(c); p.setColor(Color.argb(38, 0, 0, 0)); }
        @Override protected void onDraw(Canvas c) {
            int step = Math.max(3, dp(3));
            for (int y = 0; y < getHeight(); y += step) c.drawRect(0, y, getWidth(), y + step / 2f, p);
        }
    }

    void build() {
        boolean land = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(BG);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(28), dp(24), dp(28), dp(20));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        TextView head = label("TERMINAL LOCKED", 30, PH);
        top.addView(head, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView user = label("USER: DRAKKAR", 26, DIM);
        top.addView(user);
        col.addView(top);
        View rule = new View(this); rule.setBackgroundColor(FAINT);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, dp(2)); rp.topMargin = dp(8);
        col.addView(rule, rp);

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setGravity(Gravity.CENTER);
        clock = label("", land ? 150 : 130, PH);
        clock.setGravity(Gravity.CENTER);
        clock.setShadowLayer(dp(10), 0, 0, Color.argb(160, 51, 255, 102));
        mid.addView(clock);
        date = label("", 34, DIM);
        date.setGravity(Gravity.CENTER);
        mid.addView(date);
        status = label("", 28, PH);
        status.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-2, -2); sp.topMargin = dp(14);
        mid.addView(status, sp);
        col.addView(mid, new LinearLayout.LayoutParams(-1, 0, 1f));

        // Media row: works with any app that plays audio (Read Aloud included)
        audio = label("AUDIO // IDLE", 24, DIM);
        audio.setGravity(Gravity.CENTER);
        col.addView(audio, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout media = new LinearLayout(this);
        media.setOrientation(LinearLayout.HORIZONTAL);
        media.setGravity(Gravity.CENTER);
        TextView prev = button("|<", v -> mediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS));
        playBtn = button("PLAY/PAUSE", v -> mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
        TextView next = button(">|", v -> mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-2, -2);
        bp.setMargins(dp(10), dp(8), dp(10), dp(8));
        media.addView(prev, bp); media.addView(playBtn, new LinearLayout.LayoutParams(bp)); media.addView(next, new LinearLayout.LayoutParams(bp));
        col.addView(media, new LinearLayout.LayoutParams(-1, -2));

        TextView hint = label("^  SWIPE UP TO UNLOCK  ^", 26, DIM);
        hint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-1, -2); hp.topMargin = dp(14);
        col.addView(hint, hp);

        frame.addView(col, new FrameLayout.LayoutParams(-1, -1));
        Scanlines s = new Scanlines(this);
        frame.addView(s, new FrameLayout.LayoutParams(-1, -1));
        // Swipe anywhere (buttons excepted) to unlock
        frame.setOnTouchListener((v, e) -> swipe(e));
        col.setOnTouchListener((v, e) -> swipe(e));
        setContentView(frame);
    }

    boolean swipe(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: downY = e.getRawY(); return true;
            case MotionEvent.ACTION_UP:
                if (downY >= 0 && downY - e.getRawY() > dp(90)) unlock();
                downY = -1;
                return true;
        }
        return true;
    }

    /** Hand over to Android's own lock: PIN / pattern if set, otherwise it just opens. */
    void unlock() {
        if (dismissing) return;
        dismissing = true;
        KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        if (km == null || !km.isKeyguardLocked() || Build.VERSION.SDK_INT < 26) { finish(); return; }
        km.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
            @Override public void onDismissSucceeded() { finish(); }
            @Override public void onDismissCancelled() { dismissing = false; }
            @Override public void onDismissError() { dismissing = false; finish(); }
        });
    }

    void mediaKey(int code) {
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
        } catch (Exception ignored) { }
        ui.postDelayed(this::tick, 400);
    }

    void tick() {
        ui.removeCallbacksAndMessages(null);
        try {
            Date now = new Date();
            clock.setText(new SimpleDateFormat("h:mm", Locale.US).format(now));
            date.setText(new SimpleDateFormat("EEE  MMM d  //  a", Locale.US).format(now).toUpperCase(Locale.US));

            Intent bi = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            int bat = -1;
            boolean charging = false;
            if (bi != null) {
                int l = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), sc = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                bat = l < 0 ? -1 : l * 100 / Math.max(1, sc);
                int st = bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL;
            }
            int net = netLevel();
            String batTxt = "BAT " + (bat < 0 ? "?" : bat + "%") + (charging ? " CHG" : "");
            String netTxt = net == 2 ? "NET ONLINE" : net == 1 ? "NET NO INTERNET" : "NET OFFLINE";
            status.setText(batTxt + "   //   " + netTxt);
            boolean bad = (bat >= 0 && bat <= 15 && !charging) || net == 0;
            boolean warn = (bat >= 0 && bat <= 30 && !charging) || net == 1;
            status.setTextColor(bad ? RED : warn ? AMBER : PH);

            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            boolean playing = am != null && am.isMusicActive();
            audio.setText(playing ? "AUDIO // PLAYING" : "AUDIO // PAUSED");
            audio.setTextColor(playing ? PH : DIM);
            playBtn.setText(playing ? "PAUSE" : "PLAY");
        } catch (Exception ignored) { }
        ui.postDelayed(this::tick, 1000);
    }

    int netLevel() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            NetworkCapabilities nc = cm.getNetworkCapabilities(cm.getActiveNetwork());
            if (nc == null || !nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return 0;
            return nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ? 2 : 1;
        } catch (Exception e) { return 0; }
    }
}
