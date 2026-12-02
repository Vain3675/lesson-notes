package com.lessonnotes.app;

import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.LeadingMarginSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;

/** Renders the small Markdown subset the notes prompt asks for. */
final class Markdown {
    private Markdown() {}

    static CharSequence render(String md, float density) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        for (String raw : md.replace("\r", "").split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) {
                if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') sb.append('\n');
                continue;
            }
            int indent = (raw.length() - raw.replaceAll("^[ \\t]+", "").length()) / 2;
            int start = sb.length();

            if (line.startsWith("#")) {
                int level = 0;
                while (level < line.length() && line.charAt(level) == '#') level++;
                if (sb.length() > 0) {
                    sb.append('\n');
                    start = sb.length();
                }
                inline(sb, line.substring(level).trim());
                sb.setSpan(new RelativeSizeSpan(level <= 1 ? 1.45f : level == 2 ? 1.25f : 1.1f), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new StyleSpan(Typeface.BOLD), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new TypefaceSpan("serif"), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (line.matches("^[-*•] .*")) {
                sb.append("•  ");
                inline(sb, line.substring(2).trim());
                margin(sb, start, indent, 16, density);
            } else if (line.matches("^\\d+[.)] .*")) {
                int sp = line.indexOf(' ');
                sb.append(line, 0, sp).append("  ");
                inline(sb, line.substring(sp + 1).trim());
                margin(sb, start, indent, 22, density);
            } else if (line.startsWith(">")) {
                inline(sb, line.substring(1).trim());
                sb.setSpan(new StyleSpan(Typeface.ITALIC), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                margin(sb, start, indent + 1, 0, density);
            } else if (line.matches("^(-{3,}|\\*{3,})$")) {
                continue;
            } else {
                inline(sb, line);
            }
            sb.append('\n');
        }
        while (sb.length() > 0 && sb.charAt(sb.length() - 1) == '\n') sb.delete(sb.length() - 1, sb.length());
        return sb;
    }

    private static void margin(SpannableStringBuilder sb, int start, int indent, int hangDp, float density) {
        int first = Math.round(indent * 18 * density);
        sb.setSpan(new LeadingMarginSpan.Standard(first, first + Math.round(hangDp * density)), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    /** Handles **bold**, *italic* / _italic_ and `code`. */
    private static void inline(SpannableStringBuilder sb, String s) {
        int i = 0;
        while (i < s.length()) {
            char ch = s.charAt(i);
            if (s.startsWith("**", i)) {
                int end = s.indexOf("**", i + 2);
                if (end > i + 2) {
                    int st = sb.length();
                    inline(sb, s.substring(i + 2, end));
                    sb.setSpan(new StyleSpan(Typeface.BOLD), st, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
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
}
