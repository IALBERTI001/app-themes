package com.drakkar.readaloud;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Turns a book file into a list of paragraphs. Pure Java (no Android UI classes),
 * so it can be tested on a computer.
 * Reads: .docx (Word / Google Docs export), .epub, .txt, .html.
 */
public final class DocParser {

    public static final class Para {
        public final String text;
        public boolean heading;
        Para(String t, boolean h) { text = t; heading = h; }
    }

    /** Thrown with a short message the app can show on screen. */
    public static final class BadFile extends Exception {
        BadFile(String msg) { super(msg); }
    }

    // A short line like "Chapter 3", "Prologue", "IV" or "12" counts as a chapter title.
    static final Pattern CH = Pattern.compile(
            "^(chapter|prologue|epilogue|interlude|part|book|act)\\b.*|^[ivxlc]+\\.?$|^\\d{1,3}\\.?$",
            Pattern.CASE_INSENSITIVE);

    private DocParser() { }

    public static List<Para> parse(File f, String name) throws Exception {
        byte[] head = new byte[8];
        int n;
        try (InputStream in = new FileInputStream(f)) { n = in.read(head); }
        if (n <= 0) throw new BadFile("FILE IS EMPTY");
        List<Para> out;
        if (n >= 2 && head[0] == 'P' && head[1] == 'K') {
            try (ZipFile z = new ZipFile(f)) {
                if (z.getEntry("word/document.xml") != null) out = docx(z);
                else if (z.getEntry("META-INF/container.xml") != null) out = epub(z);
                else throw new BadFile("UNKNOWN ZIP FILE - USE .DOCX OR .EPUB");
            }
        } else if (n >= 4 && head[0] == '%' && head[1] == 'P' && head[2] == 'D' && head[3] == 'F') {
            throw new BadFile("PDF CAN'T BE READ ALOUD - USE THE .DOCX COPY");
        } else {
            String txt = new String(readAll(new FileInputStream(f)), StandardCharsets.UTF_8);
            if (txt.length() > 0 && txt.charAt(0) == '﻿') txt = txt.substring(1);
            String ln = name == null ? "" : name.toLowerCase(Locale.US);
            if (ln.endsWith(".doc") || ln.endsWith(".odt") || ln.endsWith(".rtf"))
                throw new BadFile("OLD FILE TYPE - SAVE AS .DOCX OR .TXT");
            if (ln.endsWith(".htm") || ln.endsWith(".html") || ln.endsWith(".xhtml")
                    || txt.trim().toLowerCase(Locale.US).matches("(?s)^<(!doctype|html).*")) out = html(txt);
            else out = text(txt);
        }
        markChapters(out);
        if (out.isEmpty()) throw new BadFile("NO TEXT FOUND IN THIS FILE");
        return out;
    }

    static void markChapters(List<Para> ps) {
        for (Para p : ps) if (!p.heading && p.text.length() < 60 && CH.matcher(p.text).matches()) p.heading = true;
    }

    static String clean(String s) { return s.replaceAll("[\\s\\u00A0]+", " ").trim(); }

    static byte[] readAll(InputStream in) throws Exception {
        try (InputStream src = in) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[32 * 1024];
            int r;
            while ((r = src.read(buf)) > 0) b.write(buf, 0, r);
            return b.toByteArray();
        }
    }

    static XmlPullParser parser(InputStream in) throws Exception {
        XmlPullParserFactory f = XmlPullParserFactory.newInstance();
        f.setNamespaceAware(false);
        XmlPullParser x = f.newPullParser();
        x.setInput(in, "UTF-8");
        return x;
    }

    // ------------------------------------------------------------------ DOCX
    static List<Para> docx(ZipFile z) throws Exception {
        List<Para> out = new ArrayList<>();
        try (InputStream in = z.getInputStream(z.getEntry("word/document.xml"))) {
            XmlPullParser x = parser(in);
            StringBuilder cur = null;
            boolean heading = false, inText = false;
            int skip = 0; // inside deleted text / field codes
            int ev;
            while ((ev = x.next()) != XmlPullParser.END_DOCUMENT) {
                String tag = x.getName();
                if (ev == XmlPullParser.START_TAG) {
                    if ("w:p".equals(tag)) { cur = new StringBuilder(); heading = false; }
                    else if ("w:del".equals(tag) || "w:instrText".equals(tag) || "w:delText".equals(tag)) skip++;
                    else if ("w:pStyle".equals(tag)) {
                        String v = x.getAttributeValue(null, "w:val");
                        if (v != null) {
                            String lv = v.toLowerCase(Locale.US).replace(" ", "");
                            heading = lv.equals("title") || lv.equals("heading1") || lv.equals("heading2") || lv.equals("heading3");
                        }
                    }
                    else if ("w:t".equals(tag)) inText = true;
                    else if (("w:tab".equals(tag) || "w:br".equals(tag) || "w:cr".equals(tag)) && cur != null && skip == 0) cur.append(' ');
                } else if (ev == XmlPullParser.TEXT) {
                    if (inText && skip == 0 && cur != null) cur.append(x.getText());
                } else if (ev == XmlPullParser.END_TAG) {
                    if ("w:t".equals(tag)) inText = false;
                    else if ("w:del".equals(tag) || "w:instrText".equals(tag) || "w:delText".equals(tag)) skip = Math.max(0, skip - 1);
                    else if ("w:p".equals(tag) && cur != null) {
                        String t = clean(cur.toString());
                        if (!t.isEmpty()) out.add(new Para(t, heading));
                        cur = null;
                    }
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ EPUB
    static List<Para> epub(ZipFile z) throws Exception {
        String container = new String(readAll(z.getInputStream(z.getEntry("META-INF/container.xml"))), StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("full-path=\"([^\"]+)\"").matcher(container);
        if (!m.find()) throw new BadFile("BROKEN EPUB");
        String opfPath = m.group(1);
        ZipEntry opfE = z.getEntry(opfPath);
        if (opfE == null) throw new BadFile("BROKEN EPUB");
        String base = opfPath.contains("/") ? opfPath.substring(0, opfPath.lastIndexOf('/') + 1) : "";
        Map<String, String> manifest = new HashMap<>();
        List<String> spine = new ArrayList<>();
        try (InputStream in = z.getInputStream(opfE)) {
            XmlPullParser x = parser(in);
            int ev;
            while ((ev = x.next()) != XmlPullParser.END_DOCUMENT) {
                if (ev != XmlPullParser.START_TAG) continue;
                String tag = x.getName();
                int c = tag.indexOf(':');
                if (c >= 0) tag = tag.substring(c + 1);
                if ("item".equals(tag)) manifest.put(x.getAttributeValue(null, "id"), x.getAttributeValue(null, "href"));
                else if ("itemref".equals(tag)) spine.add(x.getAttributeValue(null, "idref"));
            }
        }
        List<Para> out = new ArrayList<>();
        for (String id : spine) {
            String href = manifest.get(id);
            if (href == null) continue;
            String path = java.net.URLDecoder.decode(base + href, "UTF-8");
            ZipEntry e = z.getEntry(path);
            if (e == null) continue;
            out.addAll(html(new String(readAll(z.getInputStream(e)), StandardCharsets.UTF_8)));
        }
        return out;
    }

    // ------------------------------------------------------------------ HTML
    static final Pattern BLOCK = Pattern.compile("(?is)<(h[1-6]|p|li|blockquote|div|td|tr|br)\\b[^>]*>|</(h[1-6]|p|li|blockquote|div|td|tr)>");

    static List<Para> html(String s) {
        s = s.replaceAll("(?is)<(script|style|head|nav)\\b.*?</\\1>", " ");
        s = s.replaceAll("(?s)<!--.*?-->", " ");
        List<Para> out = new ArrayList<>();
        Matcher m = BLOCK.matcher(s);
        int last = 0;
        boolean heading = false;
        while (m.find()) {
            add(out, s.substring(last, m.start()), heading);
            String open = m.group(1);
            if (open != null) heading = open.toLowerCase(Locale.US).matches("h[1-3]");
            else heading = false;
            last = m.end();
        }
        add(out, s.substring(last), heading);
        return out;
    }

    static void add(List<Para> out, String raw, boolean heading) {
        String t = clean(entities(raw.replaceAll("(?s)<[^>]*>", "")));
        if (!t.isEmpty()) out.add(new Para(t, heading));
    }

    static String entities(String s) {
        if (s.indexOf('&') < 0) return s;
        Matcher m = Pattern.compile("&(#x[0-9a-fA-F]+|#\\d+|[a-zA-Z]+);").matcher(s);
        StringBuffer b = new StringBuffer();
        while (m.find()) {
            String e = m.group(1), r;
            try {
                if (e.startsWith("#x") || e.startsWith("#X")) r = new String(Character.toChars(Integer.parseInt(e.substring(2), 16)));
                else if (e.startsWith("#")) r = new String(Character.toChars(Integer.parseInt(e.substring(1))));
                else {
                    switch (e) {
                        case "amp": r = "&"; break;
                        case "lt": r = "<"; break;
                        case "gt": r = ">"; break;
                        case "quot": r = "\""; break;
                        case "apos": r = "'"; break;
                        case "nbsp": r = " "; break;
                        case "rsquo": r = "’"; break;
                        case "lsquo": r = "‘"; break;
                        case "rdquo": r = "”"; break;
                        case "ldquo": r = "“"; break;
                        case "mdash": r = "—"; break;
                        case "ndash": r = "–"; break;
                        case "hellip": r = "…"; break;
                        default: r = m.group(0);
                    }
                }
            } catch (Exception ex) { r = m.group(0); }
            m.appendReplacement(b, Matcher.quoteReplacement(r));
        }
        m.appendTail(b);
        return b.toString();
    }

    // ------------------------------------------------------------------ TXT
    static List<Para> text(String txt) {
        txt = txt.replace("\r\n", "\n").replace('\r', '\n');
        String[] parts = txt.matches("(?s).*\\n\\s*\\n.*") ? txt.split("\\n\\s*\\n+") : txt.split("\n");
        List<Para> out = new ArrayList<>();
        for (String p : parts) {
            boolean md = p.matches("(?s)^\\s*#{1,3}\\s+.*");
            String t = clean(p.replaceAll("^\\s*#{1,6}\\s+", ""));
            if (!t.isEmpty()) out.add(new Para(t, md));
        }
        return out;
    }

    // ------------------------------------------------------------------ what the voice says
    // A terminal prompt at the start of a line: "> HELLO", ">_ hello", ">>> print(x)".
    static final Pattern PROMPT_START = Pattern.compile("^\\s*(?:>_|>+)(?:\\s+|$)");
    // A second prompt on the same line. It follows the end of a sentence or a clause, so a real
    // comparison such as "charge > 0" or "len(x) > 3" is left alone and is still read out.
    static final Pattern PROMPT_MID = Pattern.compile("(?<=[.!?\u2026,;:\u2014\"\u201d\u2019*])\\s+(?:>_|>+)\\s+");

    /** The text to speak: the paragraph without its terminal prompt signs. The screen still shows them. */
    public static String spoken(String t) {
        if (t.indexOf('>') < 0) return t;
        return PROMPT_MID.matcher(PROMPT_START.matcher(t).replaceFirst("")).replaceAll(" ").trim();
    }

    // ------------------------------------------------------------------ speech chunks
    /** Splits a paragraph into pieces of at most ~max characters, at sentence ends when it can. */
    public static List<String> chunks(String t, int max) {
        List<String> sentences = new ArrayList<>();
        Matcher m = Pattern.compile("[.!?…]*[^.!?…]+(?:[.!?…]+[\"'”’)\\]]*|$)\\s*").matcher(t);
        while (m.find()) if (m.group().length() > 0) sentences.add(m.group());
        if (sentences.isEmpty()) sentences.add(t);
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (String s : sentences) {
            if (cur.length() + s.length() > max && cur.length() > 0) { out.add(cur.toString().trim()); cur.setLength(0); }
            if (s.length() > max) {
                for (String w : s.split("\\s+")) {
                    if (cur.length() + w.length() + 1 > max && cur.length() > 0) { out.add(cur.toString().trim()); cur.setLength(0); }
                    if (cur.length() > 0) cur.append(' ');
                    cur.append(w);
                }
                cur.append(' ');
            } else cur.append(s);
        }
        if (cur.toString().trim().length() > 0) out.add(cur.toString().trim());
        List<String> clean = new ArrayList<>();
        for (String c : out) if (!c.isEmpty()) clean.add(c);
        return clean;
    }
}
