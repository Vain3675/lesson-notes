package com.lessonnotes.app;

import android.content.Context;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.LeadingMarginSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;

/** Renders the small Markdown subset the prompts ask for, as styled text or as HTML. */
final class Markdown {
    private Markdown() {}

    static CharSequence render(Context c, String md) {
        float density = c.getResources().getDisplayMetrics().density;
        int hl = c.getColor(R.color.highlight);
        SpannableStringBuilder sb = new SpannableStringBuilder();
        for (String raw : md.replace("\r", "").split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) {
                if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') sb.append('\n');
                continue;
            }
            int indent = indent(raw);
            int start = sb.length();

            if (line.startsWith("#")) {
                int level = 0;
                while (level < line.length() && line.charAt(level) == '#') level++;
                if (sb.length() > 0) {
                    sb.append('\n');
                    start = sb.length();
                }
                inline(sb, line.substring(level).trim(), hl);
                sb.setSpan(new RelativeSizeSpan(level <= 1 ? 1.45f : level == 2 ? 1.25f : 1.1f), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new StyleSpan(Typeface.BOLD), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new TypefaceSpan("serif"), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (isBullet(line)) {
                sb.append("•  ");
                inline(sb, line.substring(2).trim(), hl);
                margin(sb, start, indent, 16, density);
            } else if (line.matches("^\\d+[.)] .*")) {
                int sp = line.indexOf(' ');
                sb.append(line, 0, sp).append("  ");
                inline(sb, line.substring(sp + 1).trim(), hl);
                margin(sb, start, indent, 22, density);
            } else if (line.startsWith(">")) {
                inline(sb, line.substring(1).trim(), hl);
                sb.setSpan(new StyleSpan(Typeface.ITALIC), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                margin(sb, start, indent + 1, 0, density);
            } else if (line.matches("^(-{3,}|\\*{3,})$")) {
                continue;
            } else {
                inline(sb, line, hl);
            }
            sb.append('\n');
        }
        while (sb.length() > 0 && sb.charAt(sb.length() - 1) == '\n') sb.delete(sb.length() - 1, sb.length());
        return sb;
    }

    private static int indent(String raw) {
        int n = 0;
        while (n < raw.length() && (raw.charAt(n) == ' ' || raw.charAt(n) == '\t')) n++;
        return n / 2;
    }

    private static boolean isBullet(String line) {
        return line.length() > 2 && (line.charAt(0) == '-' || line.charAt(0) == '*' || line.charAt(0) == '•') && line.charAt(1) == ' ';
    }

    private static void margin(SpannableStringBuilder sb, int start, int indent, int hangDp, float density) {
        int first = Math.round(indent * 18 * density);
        sb.setSpan(new LeadingMarginSpan.Standard(first, first + Math.round(hangDp * density)), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    /** Handles **bold**, ==highlight==, *italic* / _italic_ and `code`. */
    private static void inline(SpannableStringBuilder sb, String s, int hl) {
        int i = 0;
        while (i < s.length()) {
            char ch = s.charAt(i);
            if (s.startsWith("**", i)) {
                int end = s.indexOf("**", i + 2);
                if (end > i + 2) {
                    int st = sb.length();
                    inline(sb, s.substring(i + 2, end), hl);
                    sb.setSpan(new StyleSpan(Typeface.BOLD), st, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = end + 2;
                    continue;
                }
            } else if (s.startsWith("==", i)) {
                int end = s.indexOf("==", i + 2);
                if (end > i + 2) {
                    int st = sb.length();
                    inline(sb, s.substring(i + 2, end), hl);
                    sb.setSpan(new BackgroundColorSpan(hl), st, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = end + 2;
                    continue;
                }
            } else if ((ch == '*' || ch == '_') && i + 1 < s.length() && !Character.isWhitespace(s.charAt(i + 1))
                    && (ch == '*' || i == 0 || !Character.isLetterOrDigit(s.charAt(i - 1)))) {
                int end = s.indexOf(ch, i + 1);
                if (end > i + 1 && !Character.isWhitespace(s.charAt(end - 1))) {
                    int st = sb.length();
                    sb.append(s, i + 1, end);
                    sb.setSpan(new StyleSpan(Typeface.ITALIC), st, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = end + 1;
                    continue;
                }
            } else if (ch == '`') {
                int end = s.indexOf('`', i + 1);
                if (end > i + 1) {
                    int st = sb.length();
                    sb.append(s, i + 1, end);
                    sb.setSpan(new TypefaceSpan("monospace"), st, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = end + 1;
                    continue;
                }
            }
            sb.append(ch);
            i++;
        }
    }

    /** HTML version, used for PDF export. */
    static String toHtml(String md) {
        StringBuilder out = new StringBuilder();
        boolean inList = false;
        for (String raw : md.replace("\r", "").split("\n")) {
            String line = raw.trim();
            boolean bullet = isBullet(line);
            if (!bullet && inList) {
                out.append("</ul>");
                inList = false;
            }
            if (line.isEmpty() || line.matches("^(-{3,}|\\*{3,})$")) continue;
            if (line.startsWith("#")) {
                int level = 0;
                while (level < line.length() && line.charAt(level) == '#') level++;
                int h = Math.min(4, level + 1);
                out.append("<h").append(h).append('>').append(inlineHtml(line.substring(level).trim())).append("</h").append(h).append('>');
            } else if (bullet) {
                if (!inList) {
                    out.append("<ul>");
                    inList = true;
                }
                out.append("<li style=\"margin-left:").append(indent(raw) * 18).append("px\">")
                        .append(inlineHtml(line.substring(2).trim())).append("</li>");
            } else if (line.startsWith(">")) {
                out.append("<blockquote>").append(inlineHtml(line.substring(1).trim())).append("</blockquote>");
            } else {
                out.append("<p>").append(inlineHtml(line)).append("</p>");
            }
        }
        if (inList) out.append("</ul>");
        return out.toString();
    }

    static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String inlineHtml(String s) {
        s = escape(s);
        s = s.replaceAll("\\*\\*(.+?)\\*\\*", "<b>$1</b>");
        s = s.replaceAll("==(.+?)==", "<mark>$1</mark>");
        s = s.replaceAll("(?<![\\w*])\\*(?!\\s)(.+?)(?<!\\s)\\*(?![\\w*])", "<i>$1</i>");
        s = s.replaceAll("`(.+?)`", "<code>$1</code>");
        return s;
    }
}
