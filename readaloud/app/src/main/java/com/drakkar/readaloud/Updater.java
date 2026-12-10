package com.drakkar.readaloud;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Self-update: on open, asks GitHub for the newest "readaloud-N" release.
 * If N is higher than this app's version, the app offers it. Installing takes one tap.
 */
public final class Updater {

    static final String REPO = "IALBERTI001/app-themes";
    static final String TAG = "readaloud-";
    static final String RELEASES = "https://github.com/" + REPO + "/releases";

    public static final class Release { public int build; public String url, page; public long size; }

    public interface Progress { void at(int pct); }

    private Updater() { }

    public static int installedBuild(Context c) {
        try {
            return (int) c.getPackageManager().getPackageInfo(c.getPackageName(), 0).getLongVersionCode();
        } catch (PackageManager.NameNotFoundException e) { return 0; }
    }

    static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(10000);
        h.setReadTimeout(20000);
        h.setInstanceFollowRedirects(true);
        h.setRequestProperty("User-Agent", "ReadAloud-Android");
        h.setRequestProperty("Accept", "application/vnd.github+json");
        return h;
    }

    /** Newest release on GitHub, or null. Throws when offline. Run off the main thread. */
    public static Release newest() throws Exception {
        HttpURLConnection h = open("https://api.github.com/repos/" + REPO + "/releases?per_page=30");
        try {
            if (h.getResponseCode() != 200) throw new Exception("HTTP " + h.getResponseCode());
            String body = new String(DocParser.readAll(h.getInputStream()), "UTF-8");
            JSONArray a = new JSONArray(body);
            Release best = null;
            for (int i = 0; i < a.length(); i++) {
                JSONObject r = a.getJSONObject(i);
                String tag = r.optString("tag_name", "");
                if (!tag.startsWith(TAG) || r.optBoolean("draft") || r.optBoolean("prerelease")) continue;
                int n;
                try { n = Integer.parseInt(tag.substring(TAG.length())); } catch (Exception e) { continue; }
                JSONArray assets = r.optJSONArray("assets");
                if (assets == null) continue;
                for (int k = 0; k < assets.length(); k++) {
                    JSONObject as = assets.getJSONObject(k);
                    if (!as.optString("name").endsWith(".apk")) continue;
                    if (best == null || n > best.build) {
                        best = new Release();
                        best.build = n;
                        best.url = as.optString("browser_download_url");
                        best.size = as.optLong("size");
                        best.page = r.optString("html_url", RELEASES);
                    }
                }
            }
            return best;
        } finally { h.disconnect(); }
    }

    /** Downloads the APK straight into Android's installer. Android then shows its Install screen. */
    public static void install(Context c, Release r, Progress p) throws Exception {
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        sp.setAppPackageName(c.getPackageName());
        if (r.size > 0) sp.setSize(r.size);
        if (Build.VERSION.SDK_INT >= 31) sp.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = pi.createSession(sp);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            HttpURLConnection h = open(r.url);
            h.setRequestProperty("Accept", "application/octet-stream");
            try (InputStream in = h.getInputStream(); OutputStream out = s.openWrite("app.apk", 0, r.size > 0 ? r.size : -1)) {
                long total = r.size > 0 ? r.size : h.getContentLengthLong(), got = 0;
                byte[] buf = new byte[64 * 1024];
                int n, last = -1;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    got += n;
                    int pct = total > 0 ? (int) (got * 100 / total) : -1;
                    if (pct != last) { last = pct; p.at(pct); }
                }
                s.fsync(out);
            } finally { h.disconnect(); }
            Intent done = new Intent(c, Done.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            PendingIntent cb = PendingIntent.getBroadcast(c, id, done, flags);
            s.commit(cb.getIntentSender());
        } catch (Exception e) {
            try { pi.abandonSession(id); } catch (Exception ignored) { }
            throw e;
        }
    }

    /** Hears back from the installer. Shows Android's Install screen when it asks for it. */
    public static class Done extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                @SuppressWarnings("deprecation")
                Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try { c.startActivity(confirm); } catch (Exception e) { toast(c, "Tap the update again to install."); }
                }
            } else if (st != PackageInstaller.STATUS_SUCCESS) {
                String msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                toast(c, "Update did not install" + (msg == null ? "." : ": " + msg));
                c.getSharedPreferences("update", Context.MODE_PRIVATE).edit().putBoolean("failed", true).apply();
            }
        }

        static void toast(Context c, String s) { Toast.makeText(c, s, Toast.LENGTH_LONG).show(); }
    }
}
