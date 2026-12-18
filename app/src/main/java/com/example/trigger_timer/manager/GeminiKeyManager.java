package com.example.trigger_timer.manager;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.util.Log;

import com.example.trigger_timer.model.ApiKeyEntry;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Manages multiple Gemini API keys, persistent Keystore AES-256 encryption,
 * seamless migration from legacy single-key storage, thread-safe selection,
 * automatic cooldown, and 429 rate limit rotation.
 */
public class GeminiKeyManager {

    private static final String TAG = "GeminiKeyManager";
    private static final String PREF_NAME = "secure_gemini_prefs";

    // Multi-key preference entries
    private static final String KEY_MULTI_KEYS_JSON = "enc_gemini_keys_list_json";
    private static final String KEY_ACTIVE_KEY_ID = "active_gemini_key_id";

    // Legacy single-key entries (for seamless migration)
    private static final String LEGACY_KEY_ENCRYPTED_API_KEY = "enc_gemini_api_key";
    private static final String LEGACY_KEY_IV = "enc_gemini_iv";

    // Keystore configuration
    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "TriggerTimerGeminiKey";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_TAG_LENGTH = 128;

    // Default rate limit cooldown (60 seconds)
    public static final long DEFAULT_COOLDOWN_MS = 60_000L;

    private static GeminiKeyManager instance;
    private final SharedPreferences preferences;
    private final List<ApiKeyEntry> keyList = new ArrayList<>();
    private String activeKeyId = null;

    private GeminiKeyManager(Context context) {
        this.preferences = context.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        loadKeys();
    }

    /**
     * Test constructor allowing injection of mock keys without SharedPreferences/Keystore.
     */
    public GeminiKeyManager(List<ApiKeyEntry> testKeys) {
        this.preferences = null;
        if (testKeys != null) {
            this.keyList.addAll(testKeys);
            if (!keyList.isEmpty()) {
                this.activeKeyId = keyList.get(0).getId();
            }
        }
    }

    public static synchronized GeminiKeyManager getInstance(Context context) {
        if (instance == null) {
            instance = new GeminiKeyManager(context);
        }
        return instance;
    }

    /**
     * Loads keys from storage. If no multi-key list exists, migrates legacy single key.
     */
    private synchronized void loadKeys() {
        keyList.clear();
        String jsonString = preferences.getString(KEY_MULTI_KEYS_JSON, null);
        activeKeyId = preferences.getString(KEY_ACTIVE_KEY_ID, null);

        if (jsonString != null && !jsonString.trim().isEmpty()) {
            try {
                JSONArray array = new JSONArray(jsonString);
                for (int i = 0; i < array.length(); i++) {
                    JSONObject obj = array.getJSONObject(i);
                    ApiKeyEntry entry = ApiKeyEntry.fromJson(obj);
                    if (entry != null) {
                        keyList.add(entry);
                    }
                }
                sortKeys();
            } catch (Exception e) {
                Log.e(TAG, "Failed to parse stored API keys JSON", e);
            }
        }

        // Check if migration from legacy single key is needed
        if (keyList.isEmpty()) {
            checkAndMigrateLegacyKey();
        }

        ensureActiveKeyValid();
    }

    /**
     * Migrates the existing single API key from previous versions without data loss.
     */
    private synchronized void checkAndMigrateLegacyKey() {
        String legacyEnc = preferences.getString(LEGACY_KEY_ENCRYPTED_API_KEY, null);
        String legacyIv = preferences.getString(LEGACY_KEY_IV, null);

        if (legacyEnc != null && legacyIv != null) {
            try {
                // Verify that the legacy key can be decrypted successfully
                String decrypted = decryptRawKey(legacyEnc, legacyIv);
                if (decrypted != null && !decrypted.trim().isEmpty()) {
                    ApiKeyEntry defaultEntry = new ApiKeyEntry(
                            "メインキー",
                            legacyEnc,
                            legacyIv,
                            true,
                            0
                    );
                    defaultEntry.setCachedDecryptedKey(decrypted);
                    keyList.add(defaultEntry);
                    activeKeyId = defaultEntry.getId();
                    saveKeysToPreferences();
                    Log.i(TAG, "Migrated legacy single Gemini API key to multi-key configuration successfully.");
                }
            } catch (Exception e) {
                Log.e(TAG, "Failed to migrate legacy API key", e);
            }
        }
    }

    private synchronized void sortKeys() {
        Collections.sort(keyList, Comparator.comparingInt(ApiKeyEntry::getOrder));
    }

    private synchronized void ensureActiveKeyValid() {
        if (keyList.isEmpty()) {
            activeKeyId = null;
            return;
        }

        // Verify if current activeKeyId is valid and enabled
        for (ApiKeyEntry entry : keyList) {
            if (entry.getId().equals(activeKeyId) && entry.isEnabled()) {
                return;
            }
        }

        // Fallback: pick the first enabled key
        for (ApiKeyEntry entry : keyList) {
            if (entry.isEnabled()) {
                activeKeyId = entry.getId();
                if (preferences != null) {
                    preferences.edit().putString(KEY_ACTIVE_KEY_ID, activeKeyId).apply();
                }
                return;
            }
        }

        // If none are enabled, keep first key as fallback activeKeyId
        activeKeyId = keyList.get(0).getId();
        if (preferences != null) {
            preferences.edit().putString(KEY_ACTIVE_KEY_ID, activeKeyId).apply();
        }
    }

    private synchronized void saveKeysToPreferences() {
        if (preferences == null) return;
        try {
            JSONArray array = new JSONArray();
            for (ApiKeyEntry entry : keyList) {
                array.put(entry.toJson());
            }
            preferences.edit()
                    .putString(KEY_MULTI_KEYS_JSON, array.toString())
                    .putString(KEY_ACTIVE_KEY_ID, activeKeyId)
                    .apply();
        } catch (Exception e) {
            Log.e(TAG, "Failed to save API keys to preferences", e);
        }
    }

    // ─────────────────────────────────────────────────────────────
    // Key Selection & Rotation
    // ─────────────────────────────────────────────────────────────

    /**
     * Retrieves the currently active ApiKeyEntry.
     */
    public synchronized ApiKeyEntry getActiveKeyEntry() {
        ensureActiveKeyValid();
        if (activeKeyId == null) return null;
        for (ApiKeyEntry entry : keyList) {
            if (entry.getId().equals(activeKeyId)) {
                return entry;
            }
        }
        return null;
    }

    /**
     * Retrieves the decrypted raw key for the active key entry.
     */
    public synchronized String getActiveRawKey() {
        ApiKeyEntry active = getActiveKeyEntry();
        if (active == null) return null;
        return getOrDecryptKey(active);
    }

    /**
     * Total number of enabled keys registered.
     */
    public synchronized int getEnabledKeyCount() {
        int count = 0;
        for (ApiKeyEntry entry : keyList) {
            if (entry.isEnabled()) count++;
        }
        return count;
    }

    /**
     * Gets 0-based index of a key in the sorted list.
     */
    public synchronized int getKeyIndex(String keyId) {
        if (keyId == null) return -1;
        for (int i = 0; i < keyList.size(); i++) {
            if (keyList.get(i).getId().equals(keyId)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Checks if at least one valid enabled API key exists.
     */
    public synchronized boolean hasValidKey() {
        ApiKeyEntry active = getActiveKeyEntry();
        if (active == null || !active.isEnabled()) return false;
        String raw = getOrDecryptKey(active);
        return raw != null && !raw.trim().isEmpty();
    }

    /**
     * Marks a key as rate-limited (HTTP 429 / Quota Exhausted) and applies a cooldown.
     */
    public synchronized void markRateLimited(String keyId, long customCooldownMs) {
        if (keyId == null) return;
        ApiKeyEntry entry = findEntryById(keyId);
        if (entry != null) {
            long cooldown = customCooldownMs > 0 ? customCooldownMs : DEFAULT_COOLDOWN_MS;
            entry.setCooldown(cooldown);
            entry.setLastStatusCode(429);
            entry.setLastStatusMessage("利用制限 (429)");
            int index = getKeyIndex(keyId);
            Log.w(TAG, String.format("[GeminiKeyManager] rateLimit keyIndex=%d status=429 (cooldown=%dms)", index, cooldown));
        }
    }

    /**
     * Rotates to the next available enabled key that has not been tried in the current turn.
     *
     * @param currentKeyId  ID of the key that just failed
     * @param triedKeyIds   Set of key IDs already attempted in this user request
     * @return Next ApiKeyEntry to use, or null if all eligible keys have been tried
     */
    public synchronized ApiKeyEntry rotateToNextKey(String currentKeyId, Set<String> triedKeyIds) {
        if (keyList.isEmpty()) return null;

        int fromIndex = getKeyIndex(currentKeyId);
        ApiKeyEntry candidate = null;

        // Phase 1: Search for an enabled, untried key that is NOT cooling down
        for (ApiKeyEntry entry : keyList) {
            if (!entry.isEnabled()) continue;
            if (triedKeyIds != null && triedKeyIds.contains(entry.getId())) continue;
            if (!entry.isCoolingDown()) {
                candidate = entry;
                break;
            }
        }

        // Phase 2: If all untried enabled keys are cooling down, select the one with lowest remaining cooldown
        if (candidate == null) {
            long minCooldown = Long.MAX_VALUE;
            for (ApiKeyEntry entry : keyList) {
                if (!entry.isEnabled()) continue;
                if (triedKeyIds != null && triedKeyIds.contains(entry.getId())) continue;
                long remaining = entry.getRemainingCooldownSec();
                if (remaining < minCooldown) {
                    minCooldown = remaining;
                    candidate = entry;
                }
            }
        }

        if (candidate != null) {
            this.activeKeyId = candidate.getId();
            if (preferences != null) {
                preferences.edit().putString(KEY_ACTIVE_KEY_ID, activeKeyId).apply();
            }
            int toIndex = getKeyIndex(candidate.getId());
            Log.i(TAG, String.format("[GeminiKeyManager] rotate from=%d to=%d (keyName=%s)", fromIndex, toIndex, candidate.getName()));
            return candidate;
        }

        Log.w(TAG, "[GeminiKeyManager] rotate failed: all available keys have been tried in this request.");
        return null;
    }

    /**
     * Called when an API request succeeds with a specific key.
     * Updates active key and clears rate limit state.
     */
    public synchronized void onKeySuccess(String keyId) {
        if (keyId == null) return;
        ApiKeyEntry entry = findEntryById(keyId);
        if (entry != null) {
            entry.clearCooldown();
            entry.setLastUsedMs(System.currentTimeMillis());
            entry.setLastStatusCode(200);
            entry.setLastStatusMessage("接続可能");
            this.activeKeyId = keyId;
            if (preferences != null) {
                preferences.edit().putString(KEY_ACTIVE_KEY_ID, activeKeyId).apply();
            }
            int index = getKeyIndex(keyId);
            Log.i(TAG, String.format("[GeminiKeyManager] success keyIndex=%d (keyName=%s)", index, entry.getName()));
        }
    }

    // ─────────────────────────────────────────────────────────────
    // CRUD Operations
    // ─────────────────────────────────────────────────────────────

    public synchronized List<ApiKeyEntry> getAllKeys() {
        return new ArrayList<>(keyList);
    }

    /**
     * Adds a new API key securely.
     */
    public synchronized boolean addKey(String name, String rawKey) {
        if (rawKey == null || rawKey.trim().isEmpty()) return false;
        String clean = rawKey.trim();
        String entryName = (name != null && !name.trim().isEmpty())
                ? name.trim()
                : "Key " + (keyList.size() + 1);

        try {
            EncryptedResult enc = encryptRawKey(clean);
            ApiKeyEntry newEntry = new ApiKeyEntry(
                    entryName,
                    enc.encryptedBase64,
                    enc.ivBase64,
                    true,
                    keyList.size()
            );
            newEntry.setCachedDecryptedKey(clean);
            keyList.add(newEntry);

            if (keyList.size() == 1 || activeKeyId == null) {
                activeKeyId = newEntry.getId();
            }

            saveKeysToPreferences();
            Log.i(TAG, "Added new API key securely: name=" + entryName);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Failed to encrypt and add new API key", e);
            return false;
        }
    }

    /**
     * Updates an existing API key. If newRawKey is null/empty, only the name is updated.
     */
    public synchronized boolean updateKey(String id, String newName, String newRawKey) {
        ApiKeyEntry entry = findEntryById(id);
        if (entry == null) return false;

        if (newName != null && !newName.trim().isEmpty()) {
            entry.setName(newName.trim());
        }

        if (newRawKey != null && !newRawKey.trim().isEmpty()) {
            String clean = newRawKey.trim();
            try {
                EncryptedResult enc = encryptRawKey(clean);
                entry.setEncryptedKey(enc.encryptedBase64);
                entry.setIv(enc.ivBase64);
                entry.setCachedDecryptedKey(clean);
                entry.clearCooldown();
            } catch (Exception e) {
                Log.e(TAG, "Failed to re-encrypt updated API key", e);
                return false;
            }
        }

        saveKeysToPreferences();
        Log.i(TAG, "Updated API key: id=" + id + ", name=" + entry.getName());
        return true;
    }

    /**
     * Deletes an API key.
     */
    public synchronized boolean deleteKey(String id) {
        ApiKeyEntry entry = findEntryById(id);
        if (entry == null) return false;

        keyList.remove(entry);
        // Re-index orders
        for (int i = 0; i < keyList.size(); i++) {
            keyList.get(i).setOrder(i);
        }

        if (id.equals(activeKeyId)) {
            activeKeyId = null;
            ensureActiveKeyValid();
        }

        saveKeysToPreferences();
        Log.i(TAG, "Deleted API key: id=" + id);
        return true;
    }

    /**
     * Toggles enabled state of a key.
     */
    public synchronized void setKeyEnabled(String id, boolean isEnabled) {
        ApiKeyEntry entry = findEntryById(id);
        if (entry != null) {
            entry.setEnabled(isEnabled);
            if (!isEnabled && id.equals(activeKeyId)) {
                ensureActiveKeyValid();
            }
            saveKeysToPreferences();
        }
    }

    /**
     * Sets a specific key as the active key manually by user.
     */
    public synchronized void setActiveKey(String id) {
        ApiKeyEntry entry = findEntryById(id);
        if (entry != null && entry.isEnabled()) {
            this.activeKeyId = id;
            if (preferences != null) {
                preferences.edit().putString(KEY_ACTIVE_KEY_ID, activeKeyId).apply();
            }
            Log.i(TAG, "Manually set active key: " + entry.getName());
        }
    }

    /**
     * Moves a key up in priority order.
     */
    public synchronized boolean moveKeyUp(String id) {
        int index = getKeyIndex(id);
        if (index <= 0) return false;
        Collections.swap(keyList, index, index - 1);
        for (int i = 0; i < keyList.size(); i++) {
            keyList.get(i).setOrder(i);
        }
        saveKeysToPreferences();
        return true;
    }

    /**
     * Moves a key down in priority order.
     */
    public synchronized boolean moveKeyDown(String id) {
        int index = getKeyIndex(id);
        if (index < 0 || index >= keyList.size() - 1) return false;
        Collections.swap(keyList, index, index + 1);
        for (int i = 0; i < keyList.size(); i++) {
            keyList.get(i).setOrder(i);
        }
        saveKeysToPreferences();
        return true;
    }

    // ─────────────────────────────────────────────────────────────
    // Encryption & Decryption Helpers (Android Keystore AES-GCM)
    // ─────────────────────────────────────────────────────────────

    public synchronized String getOrDecryptKey(ApiKeyEntry entry) {
        if (entry == null) return null;
        if (entry.getCachedDecryptedKey() != null) {
            return entry.getCachedDecryptedKey();
        }

        try {
            String decrypted = decryptRawKey(entry.getEncryptedKey(), entry.getIv());
            entry.setCachedDecryptedKey(decrypted);
            return decrypted;
        } catch (Exception e) {
            entry.setLastStatusMessage("復号エラー（再登録が必要）");
            Log.e(TAG, "Failed to decrypt key: " + entry.getName(), e);
            return null;
        }
    }

    private static class EncryptedResult {
        final String encryptedBase64;
        final String ivBase64;
        EncryptedResult(String enc, String iv) {
            this.encryptedBase64 = enc;
            this.ivBase64 = iv;
        }
    }

    private EncryptedResult encryptRawKey(String plainText) throws Exception {
        SecretKey secretKey = getOrCreateSecretKey();
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, secretKey);

        byte[] iv = cipher.getIV();
        byte[] encryptedBytes = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));

        return new EncryptedResult(
                Base64.encodeToString(encryptedBytes, Base64.DEFAULT),
                Base64.encodeToString(iv, Base64.DEFAULT)
        );
    }

    private String decryptRawKey(String encryptedBase64, String ivBase64) throws Exception {
        if (encryptedBase64 == null || ivBase64 == null) return null;

        byte[] encryptedBytes = Base64.decode(encryptedBase64, Base64.DEFAULT);
        byte[] iv = Base64.decode(ivBase64, Base64.DEFAULT);

        SecretKey secretKey = getOrCreateSecretKey();
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        GCMParameterSpec spec = new GCMParameterSpec(GCM_TAG_LENGTH, iv);
        cipher.init(Cipher.DECRYPT_MODE, secretKey, spec);

        byte[] decryptedBytes = cipher.doFinal(encryptedBytes);
        return new String(decryptedBytes, StandardCharsets.UTF_8);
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

    private ApiKeyEntry findEntryById(String id) {
        if (id == null) return null;
        for (ApiKeyEntry entry : keyList) {
            if (entry.getId().equals(id)) {
                return entry;
            }
        }
        return null;
    }

    /**
     * Parses retry-after or cooldown seconds from error message if present.
     */
    public static long parseRetryAfterMs(String errorMessage) {
        if (errorMessage == null) return DEFAULT_COOLDOWN_MS;
        try {
            Pattern p = Pattern.compile("(?:retry in|retry after|retry-after)[:\\s]*(\\d+)\\s*(s|sec|seconds)?", Pattern.CASE_INSENSITIVE);
            Matcher m = p.matcher(errorMessage);
            if (m.find()) {
                long sec = Long.parseLong(m.group(1));
                if (sec > 0) {
                    return Math.min(Math.max(sec * 1000L, 10_000L), 300_000L); // Clamp 10s to 300s
                }
            }
        } catch (Exception ignored) {
        }
        return DEFAULT_COOLDOWN_MS;
    }
}
