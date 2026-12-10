package com.drakkar.readaloud;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The books saved on the tablet. Each book is stored already split into paragraphs
 * (one per line), so opening it is instant and uses little memory.
 */
public final class Library {

    static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    static final String GDOC = "application/vnd.google-apps.document";
    static final char HEAD = '\u0001';

    public static final class Book {
        public String id, name, src;
        public int paras, chapters;
        public long words, added;
    }

    /** A loaded book: its paragraphs, chapter starts and word counts. */
    public static final class Text {
        public String id, name;
        public String[] paras;
        public boolean[] head;
        public int[] chapters;      // paragraph index of each chapter title
        public long[] wordsFrom;    // words from paragraph i to the end

        public int chapterOf(int i) {
            int c = -1;
            for (int n = 0; n < chapters.length; n++) { if (chapters[n] <= i) c = n; else break; }
            return c;
        }
    }

    private Library() { }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("library", Context.MODE_PRIVATE); }

    static File dir(Context c) {
        File d = new File(c.getFilesDir(), "books");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static synchronized List<Book> list(Context c) {
        List<Book> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs(c).getString("index", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Book b = new Book();
                b.id = o.getString("id"); b.name = o.getString("name"); b.src = o.optString("src", null);
                b.paras = o.optInt("paras"); b.chapters = o.optInt("chapters");
                b.words = o.optLong("words"); b.added = o.optLong("added");
                if (new File(dir(c), b.id + ".txt").exists()) out.add(b);
            }
        } catch (Exception ignored) { }
        return out;
    }

    static synchronized void saveIndex(Context c, List<Book> books) {
        JSONArray a = new JSONArray();
        try {
            for (Book b : books) {
                JSONObject o = new JSONObject();
                o.put("id", b.id); o.put("name", b.name); if (b.src != null) o.put("src", b.src);
                o.put("paras", b.paras); o.put("chapters", b.chapters); o.put("words", b.words); o.put("added", b.added);
                a.put(o);
            }
        } catch (Exception ignored) { }
        prefs(c).edit().putString("index", a.toString()).apply();
    }

    public static Book find(Context c, String id) {
        if (id == null) return null;
        for (Book b : list(c)) if (b.id.equals(id)) return b;
        return null;
    }

    static String slug(String name) {
        String s = name.toLowerCase(Locale.US).replaceAll("\\.(docx|epub|txt|html?|xhtml)$", "")
                .replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (s.isEmpty()) s = "book";
        if (s.length() > 80) s = s.substring(0, 80);
        return s;
    }

    static String nice(String name) {
        return name.replaceAll("(?i)\\.(docx|epub|txt|html?|xhtml)$", "").trim();
    }

    /** Copies a picked file (Drive or local) in, splits it into paragraphs and saves it. */
    public static Book importUri(Context c, Uri u) throws Exception {
        String mime = c.getContentResolver().getType(u);
        String name = "Book";
        try (Cursor cur = c.getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst() && cur.getString(0) != null) name = cur.getString(0);
        } catch (Exception ignored) { }
        InputStream in;
        if (GDOC.equals(mime)) {
            // A Google Doc: ask Drive for a Word copy
            AssetFileDescriptor afd = c.getContentResolver().openTypedAssetFileDescriptor(u, DOCX, null);
            if (afd == null) throw new DocParser.BadFile("DRIVE COULD NOT EXPORT THIS DOC");
            in = afd.createInputStream();
            if (!name.toLowerCase(Locale.US).endsWith(".docx")) name = name + ".docx";
        } else {
            in = c.getContentResolver().openInputStream(u);
            if (in == null) throw new DocParser.BadFile("COULD NOT OPEN FILE");
        }
        File tmp = new File(c.getCacheDir(), "import.tmp");
        try (InputStream src = in; OutputStream dst = new FileOutputStream(tmp)) {
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = src.read(buf)) > 0) dst.write(buf, 0, r);
        }
        try {
            List<DocParser.Para> ps = DocParser.parse(tmp, name);
            return save(c, nice(name), u.toString(), ps);
        } finally {
            tmp.delete();
        }
    }

    static Book save(Context c, String name, String src, List<DocParser.Para> ps) throws Exception {
        Book b = new Book();
        b.id = slug(name); b.name = name; b.src = src; b.added = System.currentTimeMillis();
        File out = new File(dir(c), b.id + ".txt"), part = new File(dir(c), b.id + ".part");
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(part), StandardCharsets.UTF_8))) {
            for (DocParser.Para p : ps) {
                if (p.heading) { w.write(HEAD); b.chapters++; }
                w.write(p.text.replace('\n', ' '));
                w.write('\n');
                b.words += words(p.text);
            }
        }
        if (out.exists()) out.delete();
        if (!part.renameTo(out)) throw new Exception("save failed");
        b.paras = ps.size();
        List<Book> all = list(c);
        for (int i = all.size() - 1; i >= 0; i--) if (all.get(i).id.equals(b.id)) all.remove(i);
        all.add(0, b);
        saveIndex(c, all);
        return b;
    }

    static int words(String s) {
        int n = 0;
        boolean in = false;
        for (int i = 0; i < s.length(); i++) {
            boolean sp = s.charAt(i) == ' ';
            if (!sp && !in) n++;
            in = !sp;
        }
        return n;
    }

    public static Text load(Context c, String id) {
        Book b = find(c, id);
        if (b == null) return null;
        List<String> lines = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(new File(dir(c), id + ".txt")), StandardCharsets.UTF_8))) {
            String l;
            while ((l = r.readLine()) != null) if (!l.isEmpty()) lines.add(l);
        } catch (Exception e) {
            return null;
        }
        if (lines.isEmpty()) return null;
        Text t = new Text();
        t.id = id; t.name = b.name;
        int n = lines.size();
        t.paras = new String[n]; t.head = new boolean[n]; t.wordsFrom = new long[n + 1];
        List<Integer> ch = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String l = lines.get(i);
            if (l.charAt(0) == HEAD) { t.head[i] = true; l = l.substring(1); ch.add(i); }
            t.paras[i] = l;
        }
        for (int i = n - 1; i >= 0; i--) t.wordsFrom[i] = t.wordsFrom[i + 1] + words(t.paras[i]);
        t.chapters = new int[ch.size()];
        for (int i = 0; i < ch.size(); i++) t.chapters[i] = ch.get(i);
        return t;
    }

    public static void remove(Context c, String id) {
        new File(dir(c), id + ".txt").delete();
        List<Book> all = list(c);
        for (int i = all.size() - 1; i >= 0; i--) if (all.get(i).id.equals(id)) all.remove(i);
        saveIndex(c, all);
        c.getSharedPreferences("reader", Context.MODE_PRIVATE).edit()
                .remove("pos_" + id).remove("chunk_" + id).remove("at_" + id).apply();
    }

    // ---- reading position, kept per book ----
    public static int pos(Context c, String id) { return c.getSharedPreferences("reader", Context.MODE_PRIVATE).getInt("pos_" + id, 0); }
    public static long lastAt(Context c, String id) { return c.getSharedPreferences("reader", Context.MODE_PRIVATE).getLong("at_" + id, 0); }
}
