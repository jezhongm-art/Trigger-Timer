package com.example.trigger_timer.model;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Objects;
import java.util.UUID;

/**
 * Model representing a registered Gemini API key with encryption metadata,
 * user display configuration, and runtime rotation/cooldown state.
 */
public class ApiKeyEntry {

    private final String id;
    private String name;
    private String encryptedKey;
    private String iv;
    private boolean isEnabled;
    private int order;

    // Ephemeral / Runtime in-memory state (not persisted across process restart)
    private transient String cachedDecryptedKey;
    private transient long cooldownUntilMs = 0;
    private transient long lastUsedMs = 0;
    private transient int lastStatusCode = 0;
    private transient String lastStatusMessage = "";

    public ApiKeyEntry(String name, String encryptedKey, String iv, boolean isEnabled, int order) {
        this(UUID.randomUUID().toString(), name, encryptedKey, iv, isEnabled, order);
    }

    public ApiKeyEntry(String id, String name, String encryptedKey, String iv, boolean isEnabled, int order) {
        this.id = (id != null && !id.trim().isEmpty()) ? id : UUID.randomUUID().toString();
        this.name = (name != null && !name.trim().isEmpty()) ? name.trim() : "API Key";
        this.encryptedKey = encryptedKey;
        this.iv = iv;
        this.isEnabled = isEnabled;
        this.order = order;
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        if (name != null && !name.trim().isEmpty()) {
            this.name = name.trim();
        }
    }

    public String getEncryptedKey() {
        return encryptedKey;
    }

    public void setEncryptedKey(String encryptedKey) {
        this.encryptedKey = encryptedKey;
        this.cachedDecryptedKey = null; // Clear cached decryption
    }

    public String getIv() {
        return iv;
    }

    public void setIv(String iv) {
        this.iv = iv;
        this.cachedDecryptedKey = null;
    }

    public boolean isEnabled() {
        return isEnabled;
    }

    public void setEnabled(boolean enabled) {
        isEnabled = enabled;
    }

    public int getOrder() {
        return order;
    }

    public void setOrder(int order) {
        this.order = order;
    }

    public String getCachedDecryptedKey() {
        return cachedDecryptedKey;
    }

    public void setCachedDecryptedKey(String cachedDecryptedKey) {
        this.cachedDecryptedKey = cachedDecryptedKey;
    }

    public synchronized boolean isCoolingDown() {
        return System.currentTimeMillis() < cooldownUntilMs;
    }

    public synchronized long getRemainingCooldownSec() {
        long diff = cooldownUntilMs - System.currentTimeMillis();
        return diff > 0 ? (diff + 999) / 1000 : 0;
    }

    public synchronized void setCooldown(long durationMs) {
        this.cooldownUntilMs = System.currentTimeMillis() + durationMs;
    }

    public synchronized void clearCooldown() {
        this.cooldownUntilMs = 0;
    }

    public long getLastUsedMs() {
        return lastUsedMs;
    }

    public void setLastUsedMs(long lastUsedMs) {
        this.lastUsedMs = lastUsedMs;
    }

    public int getLastStatusCode() {
        return lastStatusCode;
    }

    public void setLastStatusCode(int lastStatusCode) {
        this.lastStatusCode = lastStatusCode;
    }

    public String getLastStatusMessage() {
        return lastStatusMessage;
    }

    public void setLastStatusMessage(String lastStatusMessage) {
        this.lastStatusMessage = lastStatusMessage;
    }

    /**
     * Generates a masked representation of a raw API key (e.g. "••••••••ABCD")
     * to protect privacy on screen.
     */
    public static String getMaskedKey(String rawKey) {
        if (rawKey == null || rawKey.trim().isEmpty()) {
            return "••••••••";
        }
        String clean = rawKey.trim();
        if (clean.length() <= 8) {
            return "••••••••";
        }
        String suffix = clean.substring(clean.length() - 4);
        return "••••••••" + suffix;
    }

    /**
     * Serializes this entry to JSON for persistent storage.
     * Note: Only encrypted data and configuration metadata are stored.
     */
    public JSONObject toJson() throws JSONException {
        JSONObject json = new JSONObject();
        json.put("id", id);
        json.put("name", name);
        json.put("encryptedKey", encryptedKey);
        json.put("iv", iv);
        json.put("isEnabled", isEnabled);
        json.put("order", order);
        return json;
    }

    /**
     * Deserializes an ApiKeyEntry from a JSON object.
     */
    public static ApiKeyEntry fromJson(JSONObject json) {
        if (json == null) return null;
        String id = json.optString("id", UUID.randomUUID().toString());
        String name = json.optString("name", "API Key");
        String encryptedKey = json.optString("encryptedKey", "");
        String iv = json.optString("iv", "");
        boolean isEnabled = json.optBoolean("isEnabled", true);
        int order = json.optInt("order", 0);
        return new ApiKeyEntry(id, name, encryptedKey, iv, isEnabled, order);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        ApiKeyEntry that = (ApiKeyEntry) o;
        return Objects.equals(id, that.id);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id);
    }
}
