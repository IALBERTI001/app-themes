package com.drakkar.termhome;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Self-update: on load, look at this repo's GitHub releases for the newest "home-N" build.
 * If N is higher than the installed versionCode, download Terminal-Home.apk and open
 * Android's install prompt. Android itself refuses an APK signed with another key.
 * Any network error is silent (unless the user pressed CHECK UPDATE).
 */
class Updater {
    static final String RELEASES = "https://api.github.com/repos/IALBERTI001/app-themes/releases?per_page=30";
    static final String TAG_PREFIX = "home-";
    static final String ASSET = "Terminal-Home.apk";
    static final long MIN_GAP_MS = 60L * 60 * 1000; // check at most once an hour on auto

    interface Status { void show(String msg, int level); } // level: 0 info, 1 amber, 2 red

    static volatile boolean running = false;
    static volatile boolean awaitingAllow = false; // sent to the "install unknown apps" screen

    static long installed(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).getLongVersionCode();
        } catch (Exception e) { return 0; }
    }

    /** manual = user pressed CHECK UPDATE: skip the hourly limit and report every result. */
    static void check(Context c, SharedPreferences prefs, boolean manual, Status st) {
        if (running) return;
        long now = System.currentTimeMillis();
        if (!manual && now - prefs.getLong("upd_last", 0) < MIN_GAP_MS) return;
        running = true;
        prefs.edit().putLong("upd_last", now).apply();
        if (manual) st.show("CHECKING FOR UPDATE...", 0);
        new Thread(() -> {
            try {
                JSONArray rel = new JSONArray(get(RELEASES));
                long best = 0; String url = null;
                for (int i = 0; i < rel.length(); i++) {
                    JSONObject r = rel.getJSONObject(i);
                    String tag = r.optString("tag_name", "");
                    if (!tag.startsWith(TAG_PREFIX) || r.optBoolean("draft") || r.optBoolean("prerelease")) continue;
                    long n;
                    try { n = Long.parseLong(tag.substring(TAG_PREFIX.length())); } catch (Exception e) { continue; }
                    JSONArray as = r.optJSONArray("assets");
                    if (as == null) continue;
                    for (int j = 0; j < as.length(); j++) {
                        JSONObject a = as.getJSONObject(j);
                        if (ASSET.equals(a.optString("name")) && n > best) { best = n; url = a.optString("browser_download_url"); }
                    }
                }
                long have = installed(c);
                if (url == null || best <= have) {
                    if (manual) st.show("UP TO DATE  BUILD " + have + "  +++", 0);
                    return;
                }
                if (!(pending(c, prefs) && prefs.getLong("upd_ready", 0) == best)) {
                    st.show("UPDATE FOUND BUILD " + best + "  DOWNLOADING...", 1);
                    prefs.edit().remove("upd_ready").apply();
                    download(url, ApkProvider.apkFile(c));
                    prefs.edit().putLong("upd_ready", best).apply();
                }
                st.show("UPDATE BUILD " + best + " READY  INSTALLING...", 1);
                install(c, st);
            } catch (Exception e) {
                if (manual) st.show("UPDATE CHECK FAILED  CHECK NET", 2);
            } finally {
                running = false;
            }
        }).start();
    }

    /** Opens Android's install prompt for the downloaded APK. Asks once for "install unknown apps". */
    static void install(Context c, Status st) {
        if (Build.VERSION.SDK_INT >= 26 && !c.getPackageManager().canRequestPackageInstalls()) {
            st.show("ALLOW INSTALLS FOR TERMINAL HOME, THEN GO BACK", 1);
            awaitingAllow = true;
            Intent s = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + c.getPackageName()));
            s.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(s);
            return; // HomeActivity.onResume finishes the install once allowed
        }
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(ApkProvider.uri(), "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
    }

    /** Called from onResume: finish an install right after the user allowed installs. */
    static void resume(Context c, SharedPreferences prefs, Status st) {
        if (!awaitingAllow) return;
        if (Build.VERSION.SDK_INT >= 26 && !c.getPackageManager().canRequestPackageInstalls()) {
            awaitingAllow = false;
            st.show("INSTALLS NOT ALLOWED  SYS > CHECK UPDATE TO RETRY", 1);
            return;
        }
        awaitingAllow = false;
        if (pending(c, prefs)) install(c, st);
    }

    /** True when an update was downloaded but not installed yet (for example, waiting on the allow screen). */
    static boolean pending(Context c, SharedPreferences prefs) {
        long ready = prefs.getLong("upd_ready", 0);
        if (ready <= installed(c)) {
            if (ready != 0) { prefs.edit().remove("upd_ready").apply(); ApkProvider.apkFile(c).delete(); }
            return false;
        }
        return ApkProvider.apkFile(c).length() > 0;
    }

    static HttpURLConnection open(String u) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(u).openConnection();
        h.setConnectTimeout(10000);
        h.setReadTimeout(30000);
        h.setInstanceFollowRedirects(true);
        h.setRequestProperty("User-Agent", "TerminalHome");
        h.setRequestProperty("Accept", "application/vnd.github+json");
        return h;
    }

    static String get(String u) throws Exception {
        HttpURLConnection h = open(u);
        try (InputStream in = h.getInputStream()) {
            if (h.getResponseCode() != 200) throw new Exception("http " + h.getResponseCode());
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return b.toString("UTF-8");
        } finally { h.disconnect(); }
    }

    static void download(String u, File out) throws Exception {
        File tmp = new File(out.getPath() + ".part");
        HttpURLConnection h = open(u);
        h.setRequestProperty("Accept", "application/octet-stream");
        try (InputStream in = h.getInputStream(); FileOutputStream o = new FileOutputStream(tmp)) {
            if (h.getResponseCode() != 200) throw new Exception("http " + h.getResponseCode());
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        } finally { h.disconnect(); }
        if (tmp.length() < 10000 || !tmp.renameTo(out)) { tmp.delete(); throw new Exception("bad download"); }
    }
}
