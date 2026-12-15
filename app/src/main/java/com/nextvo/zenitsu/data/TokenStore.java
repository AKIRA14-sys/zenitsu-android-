package com.nextvo.zenitsu.data;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.HashMap;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Stores the Supabase access and refresh tokens encrypted at rest.
 *
 * The encryption key is generated inside the Android Keystore (AES-256-GCM, non-exportable)
 * and each value is encrypted with a fresh random IV before it is written to the app's
 * private SharedPreferences file. No token is ever written in plain text, logged, or backed
 * up (the app declares allowBackup=false, and a restored copy from another device could not
 * be decrypted anyway because the key never leaves this device's keystore).
 *
 * This uses the platform Keystore directly rather than androidx.security-crypto, which
 * androidx itself deprecated in 2025 in favour of exactly this.
 *
 * If the keystore is unusable (for example a device where the key was invalidated), the
 * store degrades to a process-lifetime in-memory map — still never plain text — so the
 * owner is asked to sign in again instead of the app crashing on launch.
 */
public final class TokenStore {
    private static final String FILE = "zenitsu_auth";
    private static final String ALIAS = "zenitsu_auth_key";
    private static final String KEY_ACCESS = "access_token";
    private static final String KEY_REFRESH = "refresh_token";
    private static final String KEY_EXPIRES_AT = "expires_at_ms";
    private static final String KEY_EMAIL = "admin_email";
    private static final String KEY_ADMIN_ID = "admin_id";
    private static final String KEY_DEVICE_TOKEN = "fcm_token";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_TAG_BITS = 128;

    private final SharedPreferences prefs;
    private final SecretKey key;
    /** Process-lifetime fallback used only when encrypted storage is unavailable. */
    private final Map<String, String> memory = new HashMap<>();

    private TokenStore(SharedPreferences prefs, SecretKey key) {
        this.prefs = prefs;
        this.key = key;
    }

    public static TokenStore get(Context context) {
        Context app = context.getApplicationContext();
        try {
            SharedPreferences prefs = app.getSharedPreferences(FILE, Context.MODE_PRIVATE);
            return new TokenStore(prefs, loadOrCreateKey());
        } catch (GeneralSecurityException | IOException | RuntimeException e) {
            return new TokenStore(null, null);
        }
    }

    private static SecretKey loadOrCreateKey() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(ALIAS)) {
            KeyStore.Entry entry = store.getEntry(ALIAS, null);
            if (entry instanceof KeyStore.SecretKeyEntry) {
                return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
            }
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return generator.generateKey();
    }

    private String encrypt(String plain) {
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key);
            byte[] iv = cipher.getIV();
            byte[] body = cipher.doFinal(plain.getBytes("UTF-8"));
            return Base64.encodeToString(iv, Base64.NO_WRAP) + "." + Base64.encodeToString(body, Base64.NO_WRAP);
        } catch (Exception e) {
            return null;
        }
    }

    private String decrypt(String stored) {
        if (stored == null) return null;
        int dot = stored.indexOf('.');
        if (dot <= 0) return null;
        try {
            byte[] iv = Base64.decode(stored.substring(0, dot), Base64.NO_WRAP);
            byte[] body = Base64.decode(stored.substring(dot + 1), Base64.NO_WRAP);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            return new String(cipher.doFinal(body), "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    public void saveSession(String accessToken, String refreshToken, long expiresInSeconds) {
        long expiresAt = System.currentTimeMillis() + Math.max(60, expiresInSeconds) * 1000L;
        putString(KEY_ACCESS, accessToken);
        putString(KEY_REFRESH, refreshToken);
        putString(KEY_EXPIRES_AT, String.valueOf(expiresAt));
    }

    public void saveAdmin(String adminId, String email) {
        putString(KEY_ADMIN_ID, adminId);
        putString(KEY_EMAIL, email);
    }

    public String accessToken() {
        return getString(KEY_ACCESS);
    }

    public String refreshToken() {
        return getString(KEY_REFRESH);
    }

    public long expiresAt() {
        String raw = getString(KEY_EXPIRES_AT);
        if (raw == null) return 0L;
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    public String email() {
        return getString(KEY_EMAIL);
    }

    public String adminId() {
        return getString(KEY_ADMIN_ID);
    }

    /** True when there is a token and it is not about to expire. */
    public boolean hasFreshAccessToken() {
        return accessToken() != null && expiresAt() - System.currentTimeMillis() > 60_000L;
    }

    public boolean hasSession() {
        return accessToken() != null || refreshToken() != null;
    }

    public void saveDeviceToken(String token) {
        putString(KEY_DEVICE_TOKEN, token);
    }

    public String deviceToken() {
        return getString(KEY_DEVICE_TOKEN);
    }

    /** Clears the session but keeps the installation's FCM token (revoked separately). */
    public void clear() {
        String deviceToken = deviceToken();
        if (prefs != null) prefs.edit().clear().apply();
        memory.clear();
        if (deviceToken != null) putString(KEY_DEVICE_TOKEN, deviceToken);
    }

    private void putString(String name, String value) {
        if (prefs == null || key == null) {
            if (value == null) memory.remove(name);
            else memory.put(name, value);
            return;
        }
        if (value == null) {
            prefs.edit().remove(name).apply();
            return;
        }
        String cipherText = encrypt(value);
        if (cipherText == null) {
            // Encryption failed for this one value: do not fall back to plain text.
            memory.put(name, value);
            return;
        }
        prefs.edit().putString(name, cipherText).apply();
    }

    private String getString(String name) {
        if (prefs == null || key == null) return memory.get(name);
        String stored = prefs.getString(name, null);
        if (stored == null) return memory.get(name);
        String plain = decrypt(stored);
        if (plain != null) return plain;
        // Undecryptable (key changed): the caller sees no session and signs in again.
        return null;
    }
}
