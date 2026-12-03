package com.lessonnotes.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/** Small shared UI helpers. */
final class Ui {
    private Ui() {}

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static String money(double usd) {
        if (usd <= 0) return "$0.00";
        if (usd < 0.01) return "< $0.01";
        return String.format(Locale.US, "≈ $%.2f", usd);
    }

    static String errorText(Throwable e) {
        if (e instanceof java.net.UnknownHostException || e instanceof java.net.ConnectException) {
            return "No internet connection. Nothing was lost; try again when you are online.";
        }
        if (e instanceof java.net.SocketTimeoutException) return "The request timed out. Try again.";
        String m = e.getMessage();
        return m == null || m.isEmpty() ? "Something went wrong. Try again." : m;
    }

    /** Shows a prompt to add an API key. Returns true if a key is already set. */
    static boolean requireKey(Activity a) {
        if (Prefs.hasApiKey(a)) return true;
        new AlertDialog.Builder(a)
                .setTitle("Add your Claude API key")
                .setMessage("This uses Claude, so it needs your API key. You can add it in Settings.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Open Settings", (d, w) -> a.startActivity(new Intent(a, SettingsActivity.class)))
                .show();
        return false;
    }

    static TextView chip(Context c, String text, boolean selected) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(14);
        t.setTextColor(c.getColor(selected ? R.color.white : R.color.ink));
        t.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        t.setBackgroundResource(selected ? R.drawable.chip_selected : R.drawable.chip);
        t.setPadding(dp(c, 14), dp(c, 8), dp(c, 14), dp(c, 8));
        t.setClickable(true);
        t.setFocusable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(c, 8);
        t.setLayoutParams(lp);
        return t;
    }

    static EditText field(Context c, String hint, boolean multiline) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setTextSize(16);
        if (multiline) {
            e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            e.setMinLines(3);
            e.setMaxLines(8);
            e.setGravity(Gravity.TOP);
        } else {
            e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
            e.setSingleLine(true);
        }
        return e;
    }

    static TextView label(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text.toUpperCase(java.util.Locale.getDefault()));
        t.setTextSize(12);
        t.setLetterSpacing(0.06f);
        t.setTextColor(c.getColor(R.color.ink_soft));
        t.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        t.setPadding(0, dp(c, 14), 0, dp(c, 4));
        return t;
    }

    static TextView note(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(13);
        t.setTextColor(c.getColor(R.color.ink_soft));
        t.setPadding(0, dp(c, 10), 0, 0);
        return t;
    }

    /** Wraps views in a padded column for use inside a dialog. */
    static LinearLayout form(Context c, View... views) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(c, 22), dp(c, 8), dp(c, 22), 0);
        for (View v : views) l.addView(v);
        return l;
    }
}
