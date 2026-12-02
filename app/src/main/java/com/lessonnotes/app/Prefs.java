package com.lessonnotes.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONArray;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** App settings. The API key is encrypted with a key held in the Android Keystore. */
final class Prefs {
    static final String[] MODEL_NAMES = {"Claude Sonnet 5.5 (balanced)", "Claude Opus 5.5 (most thorough)", "Claude Haiku 5.5 (fastest, cheapest)", "Other model ID"};
    static final String[] MODEL_IDS = {"claude-sonnet-5-5", "claude-opus-5-5", "claude-haiku-5-5"};
    static final String[] STYLES = {"Detailed notes", "Short summary", "Study guide", "Cornell notes"};

    private static final String ALIAS = "lesson_notes_api_key";

    private Prefs() {}

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    static String model(Context c) { return sp(c).getString("model", MODEL_IDS[0]); }
    static void setModel(Context c, String v) { sp(c).edit().putString("model", v).apply(); }

    static int style(Context c) {
        int s = sp(c).getInt("style", 0);
        return s >= 0 && s < STYLES.length ? s : 0;
    }
    static void setStyle(Context c, int v) { sp(c).edit().putInt("style", v).apply(); }

    static String language(Context c) { return sp(c).getString("language", ""); }
    static void setLanguage(Context c, String v) { sp(c).edit().putString("language", v).apply(); }

    static boolean consentShown(Context c) { return sp(c).getBoolean("consent", false); }
    static void setConsentShown(Context c) { sp(c).edit().putBoolean("consent", true).apply(); }

    static boolean askedNotifications(Context c) { return sp(c).getBoolean("askedNotif", false); }
    static void setAskedNotifications(Context c) { sp(c).edit().putBoolean("askedNotif", true).apply(); }

    // ---- subjects ----

    static List<String> subjects(Context c) {
        List<String> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp(c).getString("subjects", "[]"));
            for (int i = 0; i < a.length(); i++) out.add(a.getString(i));
        } catch (Exception ignored) {
        }
        return out;
    }

    private static void setSubjects(Context c, List<String> list) {
        sp(c).edit().putString("subjects", new JSONArray(list).toString()).apply();
    }

    static void addSubject(Context c, String s) {
        List<String> list = subjects(c);
        if (!s.isEmpty() && !list.contains(s)) {
            list.add(s);
            setSubjects(c, list);
        }
    }

    static void removeSubject(Context c, String s) {
        List<String> list = subjects(c);
        list.remove(s);
        setSubjects(c, list);
        sp(c).edit().remove("instr:" + s).apply();
        if (s.equals(lastSubject(c))) setLastSubject(c, "");
    }

    /** The student's standing instructions for Claude for a subject, e.g. "always include formulas". */
    static String instructions(Context c, String subject) {
        return subject == null || subject.isEmpty() ? "" : sp(c).getString("instr:" + subject, "");
    }
    static void setInstructions(Context c, String subject, String text) {
        sp(c).edit().putString("instr:" + subject, text).apply();
    }

    static String lastSubject(Context c) { return sp(c).getString("lastSubject", ""); }
    static void setLastSubject(Context c, String s) { sp(c).edit().putString("lastSubject", s).apply(); }

    // ---- API key ----

    static boolean hasApiKey(Context c) { return sp(c).contains("key"); }

    static void setApiKey(Context c, String key) throws Exception {
        if (key.isEmpty()) {
            sp(c).edit().remove("key").apply();
            return;
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, secret());
        String iv = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP);
        String ct = Base64.encodeToString(cipher.doFinal(key.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
        sp(c).edit().putString("key", iv + ":" + ct).apply();
    }

    /** Returns the stored key, or "" if there is none or it can no longer be decrypted. */
    static String apiKey(Context c) {
        String v = sp(c).getString("key", null);
        if (v == null) return "";
        try {
            String[] p = v.split(":");
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, secret(), new GCMParameterSpec(128, Base64.decode(p[0], Base64.NO_WRAP)));
            return new String(cipher.doFinal(Base64.decode(p[1], Base64.NO_WRAP)), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private static SecretKey secret() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(ALIAS)) return (SecretKey) ks.getKey(ALIAS, null);
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        kg.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return kg.generateKey();
    }
}
