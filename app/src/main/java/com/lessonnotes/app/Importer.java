package com.lessonnotes.app;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Reads a transcript file: plain text, Markdown, SRT or VTT subtitles, or a Word .docx file. */
final class Importer {
    static final class Imported {
        String title;
        String text;
    }

    private static final int MAX_BYTES = 5 * 1024 * 1024;

    private Importer() {}

    static Imported read(Context c, Uri uri) throws IOException {
        String name = displayName(c, uri);
        byte[] bytes;
        try (InputStream in = c.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("That file could not be opened.");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > MAX_BYTES) throw new IOException("That file is too large to import (over 5 MB).");
            }
            bytes = out.toByteArray();
        }

        String text;
        String lower = name.toLowerCase(java.util.Locale.US);
        if (lower.endsWith(".docx") || (bytes.length > 4 && bytes[0] == 'P' && bytes[1] == 'K')) {
            text = docx(bytes);
        } else {
            for (int i = 0; i < Math.min(bytes.length, 4096); i++) {
                if (bytes[i] == 0) throw new IOException("That is not a text file. Choose a .txt, .md, .srt, .vtt or .docx file.");
            }
            text = new String(bytes, StandardCharsets.UTF_8);
            if (text.startsWith("﻿")) text = text.substring(1);
            if (lower.endsWith(".srt") || lower.endsWith(".vtt") || text.contains("-->")) text = subtitles(text);
        }
        text = text.trim();
        if (text.isEmpty()) throw new IOException("That file has no text in it.");

        Imported out = new Imported();
        int dot = name.lastIndexOf('.');
        out.title = (dot > 0 ? name.substring(0, dot) : name).replace('_', ' ').trim();
        if (out.title.isEmpty()) out.title = "Imported transcript";
        out.text = text;
        return out;
    }

    private static String displayName(Context c, Uri uri) {
        try (Cursor cur = c.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst() && !cur.isNull(0)) return cur.getString(0);
        } catch (Exception ignored) {
        }
        String last = uri.getLastPathSegment();
        return last == null ? "Imported transcript" : last;
    }

    /** Drops subtitle numbering, timestamps and repeated lines, leaving the spoken text. */
    private static String subtitles(String s) {
        StringBuilder out = new StringBuilder();
        String previous = "";
        boolean inNote = false;
        for (String raw : s.replace("\r", "").split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) {
                inNote = false;
                continue;
            }
            if (line.startsWith("NOTE") || line.startsWith("STYLE") || line.startsWith("REGION")) inNote = true;
            if (inNote || line.startsWith("WEBVTT") || line.contains("-->") || line.matches("^\\d+$")) continue;
            line = line.replaceAll("<[^>]+>", "").trim();
            if (line.isEmpty() || line.equals(previous)) continue;
            if (out.length() > 0) out.append(' ');
            out.append(line);
            previous = line;
        }
        return out.toString();
    }

    private static String docx(byte[] bytes) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                if (!"word/document.xml".equals(e.getName())) continue;
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = zip.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (out.size() > MAX_BYTES * 4) throw new IOException("That document is too large to import.");
                }
                String xml = out.toString("UTF-8");
                return xml.replaceAll("</w:p>", "\n").replaceAll("<w:tab/>", "\t").replaceAll("<w:br/>", "\n")
                        .replaceAll("<[^>]+>", "")
                        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&");
            }
        }
        throw new IOException("That Word file could not be read.");
    }
}
