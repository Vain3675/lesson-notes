package com.lessonnotes.app;

import android.content.Context;
import android.graphics.Typeface;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds the teacher's "this will be on the test" moments and the student's ★ marks, and highlights them. */
final class Highlights {
    private static final Pattern CUE = Pattern.compile(
            "\\b(?:(?:on|in|for) (?:the|your|this|our|a) (?:test|exam|quiz|final|midterm)s?"
                    + "|will be (?:tested|asked|examined|on (?:the|your) (?:test|exam|quiz|final))"
                    + "|make sure (?:you|to) (?:know|remember|understand|study|learn)"
                    + "|(?:this|that|it)(?: i|')s (?:really |very |super |extremely )?important"
                    + "|key (?:point|concept|idea|term|takeaway)s?"
                    + "|remember (?:this|that)"
                    + "|write (?:this|that) down"
                    + "|pay attention"
                    + "|don'?t forget"
                    + "|you (?:need|have|want|got) to know"
                    + "|(?:test|exam) question)\\b",
            Pattern.CASE_INSENSITIVE);

    private Highlights() {}

    static int cueCount(CharSequence s) {
        Matcher m = CUE.matcher(s);
        int n = 0;
        while (m.find()) n++;
        return n;
    }

    static int markCount(String s) {
        int n = 0, i = 0;
        while ((i = s.indexOf(LiveTranscribeService.MARK, i)) >= 0) {
            n++;
            i += LiveTranscribeService.MARK.length();
        }
        return n;
    }

    static CharSequence highlight(Context c, String text) {
        SpannableStringBuilder sb = new SpannableStringBuilder(text);
        apply(c, sb);
        return sb;
    }

    static void apply(Context c, Spannable s) {
        for (BackgroundColorSpan x : s.getSpans(0, s.length(), BackgroundColorSpan.class)) s.removeSpan(x);
        for (StyleSpan x : s.getSpans(0, s.length(), StyleSpan.class)) s.removeSpan(x);
        for (ForegroundColorSpan x : s.getSpans(0, s.length(), ForegroundColorSpan.class)) s.removeSpan(x);
        for (RelativeSizeSpan x : s.getSpans(0, s.length(), RelativeSizeSpan.class)) s.removeSpan(x);
        String t = s.toString();
        Matcher ts = Chunks.timestampPattern().matcher(t);
        while (ts.find()) {
            s.setSpan(new ForegroundColorSpan(c.getColor(R.color.ink_soft)), ts.start(), ts.end(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            s.setSpan(new RelativeSizeSpan(0.85f), ts.start(), ts.end(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        int hl = c.getColor(R.color.highlight);
        Matcher m = CUE.matcher(t);
        while (m.find()) {
            s.setSpan(new BackgroundColorSpan(hl), m.start(), extend(t, m.end()), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        String mark = LiveTranscribeService.MARK;
        int i = 0;
        while ((i = t.indexOf(mark, i)) >= 0) {
            int end = i + mark.length();
            s.setSpan(new BackgroundColorSpan(c.getColor(R.color.mark)), i, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            s.setSpan(new StyleSpan(Typeface.BOLD), i, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            i = end;
        }
    }

    /** Extends a cue to cover what follows it: up to the end of the sentence or about 16 words. */
    private static int extend(String t, int from) {
        int words = 0;
        int i = from;
        while (i < t.length()) {
            char ch = t.charAt(i);
            if (ch == '.' || ch == '?' || ch == '!' || ch == '[' || ch == '\n') break;
            if (Character.isWhitespace(ch) && i > from && !Character.isWhitespace(t.charAt(i - 1)) && ++words > 16) break;
            i++;
        }
        return i;
    }
}
