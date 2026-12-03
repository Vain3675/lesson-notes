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
    static final String[] STYLES = {"Detailed notes", "Short summary", "Study guide", "Cornell notes", "Exam prep",
            "Lecture outline", "Key terms & formulas"};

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

    static org.json.JSONObject quizSettings(Context c) {
        try {
            return new org.json.JSONObject(sp(c).getString("quiz", "{}"));
        } catch (Exception e) {
            return new org.json.JSONObject();
        }
    }
    static void setQuizSettings(Context c, org.json.JSONObject o) { sp(c).edit().putString("quiz", o.toString()).apply(); }

    static boolean mutedByApp(Context c) { return sp(c).getBoolean("mutedByApp", false); }
    static void setMutedByApp(Context c, boolean v) { sp(c).edit().putBoolean("mutedByApp", v).apply(); }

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

    // ---- API keys (Claude and Groq), encrypted ----

    static boolean hasApiKey(Context c) { return sp(c).contains("key"); }
    static void setApiKey(Context c, String key) throws Exception { putSecret(c, "key", key); }
    /** The Claude key, or "" if there is none. */
    static String apiKey(Context c) { return getSecret(c, "key"); }

    static final String ENGINE_LOCAL = "local";
    static final String ENGINE_GROQ = "groq";
    static final String ENGINE_PHONE = "phone";

    /** Which transcription to use: on-phone Whisper (default), Groq Whisper, or the phone's built-in recognition. */
    static String engine(Context c) {
        String e = sp(c).getString("engine", null);
        if (e == null) e = hasGroqKey(c) ? ENGINE_GROQ : ENGINE_LOCAL;
        return e;
    }
    static void setEngine(Context c, String e) { sp(c).edit().putString("engine", e).apply(); }

    /** Whisper model size; defaults to what suits this phone (downloads still need the user's go-ahead). */
    static String whisperModel(Context c) {
        String m = sp(c).getString("whisperModel", null);
        return m != null ? m : Device.recommendedModel(c);
    }
    static void setWhisperModel(Context c, String m) { sp(c).edit().putString("whisperModel", m).apply(); }

    static boolean hasGroqKey(Context c) { return sp(c).contains("groq"); }
    static void setGroqKey(Context c, String key) throws Exception { putSecret(c, "groq", key); }
    static String groqKey(Context c) { return getSecret(c, "groq"); }

    /** Two-letter language code for Whisper, from the language setting ("en-US" gives "en"), or "" for automatic. */
    static String whisperLanguage(Context c) {
        String l = language(c).trim().toLowerCase(java.util.Locale.US);
        int dash = l.indexOf('-');
        if (dash < 0) dash = l.indexOf('_');
        if (dash > 0) l = l.substring(0, dash);
        return l.matches("[a-z]{2}") ? l : "";
    }

    private static void putSecret(Context c, String name, String value) throws Exception {
        if (value.isEmpty()) {
            sp(c).edit().remove(name).apply();
            return;
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, secret());
        String iv = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP);
        String ct = Base64.encodeToString(cipher.doFinal(value.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
        sp(c).edit().putString(name, iv + ":" + ct).apply();
    }

    private static String getSecret(Context c, String name) {
        String v = sp(c).getString(name, null);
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
