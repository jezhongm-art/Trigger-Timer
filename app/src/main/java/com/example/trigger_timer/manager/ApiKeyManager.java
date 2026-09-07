package com.example.trigger_timer.manager;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Manages secure storage and retrieval of user's Gemini API key using Android Keystore AES encryption.
 * Prevents plain-text storage and ensures zero exposure in logs.
 */
public class ApiKeyManager {
    private static final String TAG = "ApiKeyManager";
    private static final String PREF_NAME = "secure_gemini_prefs";
    private static final String KEY_ENCRYPTED_API_KEY = "enc_gemini_api_key";
    private static final String KEY_IV = "enc_gemini_iv";
    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "TriggerTimerGeminiKey";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_TAG_LENGTH = 128;

    private static ApiKeyManager instance;
    private final SharedPreferences preferences;
    private volatile String cachedApiKey = null;
    private volatile boolean isCacheLoaded = false;

    private ApiKeyManager(Context context) {
        this.preferences = context.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public static synchronized ApiKeyManager getInstance(Context context) {
        if (instance == null) {
            instance = new ApiKeyManager(context);
        }
        return instance;
    }

    /**
     * Encrypts and securely saves the Gemini API key.
     */
    public synchronized boolean saveApiKey(String apiKey) {
        if (apiKey == null || apiKey.trim().isEmpty()) {
            clearApiKey();
            return false;
        }

        String cleanKey = apiKey.trim();
        try {
            SecretKey secretKey = getOrCreateSecretKey();
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, secretKey);

            byte[] iv = cipher.getIV();
            byte[] encryptedBytes = cipher.doFinal(cleanKey.getBytes(StandardCharsets.UTF_8));

            String encString = Base64.encodeToString(encryptedBytes, Base64.DEFAULT);
            String ivString = Base64.encodeToString(iv, Base64.DEFAULT);

            preferences.edit()
                    .putString(KEY_ENCRYPTED_API_KEY, encString)
                    .putString(KEY_IV, ivString)
                    .apply();

            this.cachedApiKey = cleanKey;
            this.isCacheLoaded = true;

            Log.d(TAG, "Gemini API key saved securely and cached in memory.");
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Failed to encrypt and save API key", e);
            return false;
        }
    }

    /**
     * Decrypts and returns the Gemini API key, or null if not set or invalid.
     * Uses memory cache to avoid expensive Main Thread Keystore operations.
     */
    public synchronized String getApiKey() {
        if (isCacheLoaded) {
            return cachedApiKey;
        }

        String encString = preferences.getString(KEY_ENCRYPTED_API_KEY, null);
        String ivString = preferences.getString(KEY_IV, null);

        if (encString == null || ivString == null) {
            this.cachedApiKey = null;
            this.isCacheLoaded = true;
            return null;
        }

        try {
            byte[] encryptedBytes = Base64.decode(encString, Base64.DEFAULT);
            byte[] iv = Base64.decode(ivString, Base64.DEFAULT);

            SecretKey secretKey = getOrCreateSecretKey();
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            GCMParameterSpec spec = new GCMParameterSpec(GCM_TAG_LENGTH, iv);
            cipher.init(Cipher.DECRYPT_MODE, secretKey, spec);

            byte[] decryptedBytes = cipher.doFinal(encryptedBytes);
            this.cachedApiKey = new String(decryptedBytes, StandardCharsets.UTF_8);
            this.isCacheLoaded = true;
            return cachedApiKey;
        } catch (Exception e) {
            Log.e(TAG, "Failed to decrypt API key", e);
            this.cachedApiKey = null;
            this.isCacheLoaded = true;
            return null;
        }
    }

    /**
     * Checks if a Gemini API key is currently saved (0ms in-memory check).
     */
    public synchronized boolean hasApiKey() {
        String key = getApiKey();
        return key != null && !key.trim().isEmpty();
    }

    /**
     * Deletes the stored Gemini API key.
     */
    public synchronized void clearApiKey() {
        this.cachedApiKey = null;
        this.isCacheLoaded = true;
        preferences.edit()
                .remove(KEY_ENCRYPTED_API_KEY)
                .remove(KEY_IV)
                .apply();
        Log.d(TAG, "Gemini API key cleared from storage and cache.");
    }

    private SecretKey getOrCreateSecretKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance(ANDROID_KEYSTORE);
        keyStore.load(null);

        if (keyStore.containsAlias(KEY_ALIAS)) {
            KeyStore.SecretKeyEntry entry = (KeyStore.SecretKeyEntry) keyStore.getEntry(KEY_ALIAS, null);
            if (entry != null) {
                return entry.getSecretKey();
            }
        }

        KeyGenerator keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT
        )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build();

        keyGenerator.init(spec);
        return keyGenerator.generateKey();
    }
}
