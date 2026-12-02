package com.lessonnotes.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** App settings. The API key is encrypted with a key held in the Android Keystore. */
final class Prefs {
    static final String[] MODEL_NAMES = {"Claude Sonnet 5.5 (balanced)", "Claude Opus 5.5 (most thorough)", "Claude Haiku 5.5 (fastest, cheapest)", "Other model ID"};
    static final String[] MODEL_IDS = {"claude-sonnet-5-5", "claude-opus-5-5", "claude-haiku-5-5"};
    static final String[] STYLES = {"Detailed notes", "Short summary", "Study guide with practice questions", "Flashcards"};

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

    static boolean hasApiKey(Context c) { return sp(c).contains("key"); }

    /** Server address: the one typed in Settings, otherwise the one built into the app. */
    static String serverUrl(Context c) {
        String v = sp(c).getString("server", "").trim();
        if (v.isEmpty()) v = BuildConfig.SERVER_URL.trim();
        while (v.endsWith("/")) v = v.substring(0, v.length() - 1);
        return v;
    }
    static String serverOverride(Context c) { return sp(c).getString("server", ""); }
    static void setServerUrl(Context c, String v) { sp(c).edit().putString("server", v).apply(); }

    /** Cloud mode: recordings go to the server. Used unless the person entered their own Claude key. */
    static boolean cloud(Context c) { return !hasApiKey(c) && !serverUrl(c).isEmpty(); }

    /** True when notes can be made one way or the other. */
    static boolean ready(Context c) { return hasApiKey(c) || !serverUrl(c).isEmpty(); }

    /** Random ID that identifies this install to the server for usage limits. */
    static synchronized String deviceId(Context c) {
        String id = sp(c).getString("device", null);
        if (id == null) {
            id = java.util.UUID.randomUUID().toString();
            sp(c).edit().putString("device", id).apply();
        }
        return id;
    }

    static boolean consentShown(Context c) { return sp(c).getBoolean("consent", false); }
    static void setConsentShown(Context c) { sp(c).edit().putBoolean("consent", true).apply(); }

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
