package com.example.trigger_timer.manager;

import android.content.Context;

/**
 * Backward-compatible facade for Gemini API key management.
 * Delegates all operations to GeminiKeyManager to support multi-key management and rotation.
 */
public class ApiKeyManager {

    private static ApiKeyManager instance;
    private final GeminiKeyManager keyManager;

    private ApiKeyManager(Context context) {
        this.keyManager = GeminiKeyManager.getInstance(context);
    }

    public static synchronized ApiKeyManager getInstance(Context context) {
        if (instance == null) {
            instance = new ApiKeyManager(context);
        }
        return instance;
    }

    /**
     * Saves or adds an API key to the multi-key manager.
     */
    public synchronized boolean saveApiKey(String apiKey) {
        if (apiKey == null || apiKey.trim().isEmpty()) {
            clearApiKey();
            return false;
        }
        return keyManager.addKey("メインキー", apiKey.trim());
    }

    /**
     * Returns the currently active decrypted API key, or null if none.
     */
    public synchronized String getApiKey() {
        return keyManager.getActiveRawKey();
    }

    /**
     * Checks if at least one valid Gemini API key is currently saved.
     */
    public synchronized boolean hasApiKey() {
        return keyManager.hasValidKey();
    }

    /**
     * Deletes the currently active API key.
     */
    public synchronized void clearApiKey() {
        if (keyManager.getActiveKeyEntry() != null) {
            keyManager.deleteKey(keyManager.getActiveKeyEntry().getId());
        }
    }
}
