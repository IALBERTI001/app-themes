package com.drakkar.termhome;

import android.app.WallpaperManager;
import android.content.BroadcastReceiver;
import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

/**
 * Lock screen wallpaper that matches the tablet's orientation.
 * Android shows one lock wallpaper and crops it to the screen, so a single image
 * always gets cut in one orientation. We keep a portrait and a landscape image and
 * swap the lock wallpaper when the tablet turns and right as the screen goes off.
 * The home wallpaper is never touched here.
 */
class LockWall {
    /** Bump when the lock art changes, so an auto-update re-applies it. */
    static final int VERSION = 2;

    static volatile boolean busy = false;
    static BroadcastReceiver screenOff;
    static ComponentCallbacks rotate;

    static String orient(Context c) {
        return c.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT ? "port" : "land";
    }

    /** Sets the lock wallpaper for the current orientation if it isn't set already. force = always set. */
    static void sync(Context c, SharedPreferences prefs, boolean force) {
        final Context app = c.getApplicationContext();
        final String o = orient(app);
        if (!force && o.equals(prefs.getString("lock_orient", "")) && prefs.getInt("lock_ver", 0) >= VERSION) return;
        if (busy) return;
        busy = true;
        new Thread(() -> {
            try {
                BitmapFactory.Options op = new BitmapFactory.Options();
                op.inScaled = false;
                int res = "port".equals(o) ? R.drawable.wall_lock_port : R.drawable.wall_lock_land;
                Bitmap b = BitmapFactory.decodeResource(app.getResources(), res, op);
                WallpaperManager.getInstance(app).setBitmap(b, null, true, WallpaperManager.FLAG_LOCK);
                b.recycle();
                prefs.edit().putString("lock_orient", o).putInt("lock_ver", VERSION).apply();
            } catch (Exception ignored) {
            } finally {
                busy = false;
            }
        }).start();
    }

    /** Watch for screen-off and rotation for as long as the home app runs. */
    static void watch(Context c, SharedPreferences prefs) {
        final Context app = c.getApplicationContext();
        if (screenOff == null) {
            screenOff = new BroadcastReceiver() {
                @Override public void onReceive(Context x, Intent i) {
                    sync(app, prefs, false);
                    if (LockActivity.enabled(prefs)) LockActivity.show(app);
                }
            };
            try { app.registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF)); } catch (Exception e) { screenOff = null; }
        }
        if (rotate == null) {
            rotate = new ComponentCallbacks() {
                @Override public void onConfigurationChanged(Configuration n) { sync(app, prefs, false); }
                @Override public void onLowMemory() { }
            };
            app.registerComponentCallbacks(rotate);
        }
    }
}
