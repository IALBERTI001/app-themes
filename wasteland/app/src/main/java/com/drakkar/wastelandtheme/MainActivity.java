package com.drakkar.wastelandtheme;

import android.app.Activity;
import android.app.WallpaperManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** One screen: a terminal log and one big APPLY THEME button. */
public class MainActivity extends Activity {

    static final int BG = Color.rgb(2, 10, 5);
    static final int GREEN = Color.rgb(60, 255, 120);
    static final int DIM = Color.rgb(30, 150, 70);
    static final int RED = Color.rgb(255, 70, 70);

    TextView log, statusBar;
    Button apply;
    final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(48, 96, 48, 48);

        TextView title = text("WASTE-OS v7.7  //  THEME INSTALLER", 20, GREEN);
        root.addView(title);
        root.addView(text("────────────────────────────", 16, DIM));

        log = text("> READY. TAP APPLY THEME.\n", 16, GREEN);
        ScrollView sv = new ScrollView(this);
        sv.addView(log);
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));

        apply = new Button(this);
        apply.setText("[ APPLY THEME ]");
        apply.setTextSize(22);
        apply.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        apply.setTextColor(BG);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(GREEN);
        bg.setCornerRadius(12);
        apply.setBackground(bg);
        apply.setPadding(0, 36, 0, 36);
        apply.setOnClickListener(v -> run());
        root.addView(apply, new LinearLayout.LayoutParams(-1, -2));

        statusBar = text("STATUS: IDLE", 16, DIM);
        statusBar.setGravity(Gravity.CENTER);
        statusBar.setPadding(0, 32, 0, 0);
        root.addView(statusBar);

        setContentView(root);
    }

    TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.MONOSPACE);
        return t;
    }

    void line(String s, boolean ok) {
        ui.post(() -> log.append("> " + s + (ok ? " ... OK\n" : " ... FAIL\n")));
    }

    void status(String s, int color) {
        ui.post(() -> { statusBar.setText(s); statusBar.setTextColor(color); });
    }

    void run() {
        apply.setEnabled(false);
        status("STATUS: WORKING... SETTING WALLPAPERS", GREEN);
        new Thread(() -> {
            boolean ok = setWall(R.drawable.wallpaper_home, WallpaperManager.FLAG_SYSTEM, "HOME WALLPAPER");
            ok &= setWall(R.drawable.wallpaper_lock, WallpaperManager.FLAG_LOCK, "LOCK WALLPAPER");
            boolean finalOk = ok;
            ui.post(() -> {
                apply.setEnabled(true);
                applyIcons(finalOk);
            });
        }).start();
    }

    boolean setWall(int res, int which, String name) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inScaled = false;
            Bitmap bmp = BitmapFactory.decodeResource(getResources(), res, o);
            WallpaperManager.getInstance(this).setBitmap(bmp, null, true, which);
            line(name, true);
            return true;
        } catch (Exception e) {
            line(name + " (" + e.getClass().getSimpleName() + ")", false);
            return false;
        }
    }

    boolean installed(String pkg) {
        try { getPackageManager().getPackageInfo(pkg, 0); return true; }
        catch (PackageManager.NameNotFoundException e) { return false; }
    }

    void applyIcons(boolean wallsOk) {
        String me = getPackageName();
        try {
            if (installed("com.teslacoilsw.launcher")) {          // Nova
                Intent i = new Intent("com.teslacoilsw.launcher.APPLY_ICON_THEME");
                i.setPackage("com.teslacoilsw.launcher");
                i.putExtra("com.teslacoilsw.launcher.extra.ICON_THEME_TYPE", "GO");
                i.putExtra("com.teslacoilsw.launcher.extra.ICON_THEME_PACKAGE", me);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                line("ICON PACK SENT TO NOVA", true);
            } else if (installed("app.lawnchair")) {               // Lawnchair
                Intent i = new Intent("app.lawnchair.APPLY_ICONS");
                i.setPackage("app.lawnchair");
                i.putExtra("packageName", me);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                line("ICON PACK SENT TO LAWNCHAIR", true);
            } else {
                line("NO ICON-PACK LAUNCHER FOUND", false);
                log.append("  INSTALL NOVA LAUNCHER, SET IT AS HOME,\n  THEN TAP APPLY THEME AGAIN.\n");
                status("STATUS: NEED NOVA LAUNCHER", RED);
                startActivity(new Intent(Settings.ACTION_HOME_SETTINGS));
                return;
            }
        } catch (Exception e) {
            line("ICON PACK APPLY (" + e.getClass().getSimpleName() + ")", false);
            log.append("  PICK 'WASTELAND THEME' IN YOUR LAUNCHER'S\n  ICON STYLE SETTINGS.\n");
            status("STATUS: ICONS NEED ONE MANUAL STEP", RED);
            return;
        }
        if (wallsOk) status("STATUS: THEME APPLIED - ALL SYSTEMS OK", GREEN);
        else status("STATUS: WALLPAPER FAILED - CHECK LOG", RED);
    }
}
