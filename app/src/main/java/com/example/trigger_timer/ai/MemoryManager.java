package com.example.trigger_timer.ai;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.example.trigger_timer.ai.model.ConversationMemory;

import org.json.JSONObject;

/**
 * Manages persistence and retrieval of structured ConversationMemory.
 */
public class MemoryManager {
    private static final String TAG = "MemoryManager";
    private static final String PREF_NAME = "gemini_conversation_memory_prefs";
    private static final String KEY_CONVERSATION_MEMORY = "conversation_memory_json";

    private static MemoryManager instance;
    private final SharedPreferences preferences;
    private ConversationMemory cachedMemory;

    private MemoryManager(Context context) {
        this.preferences = context.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        loadMemory();
    }

    public static synchronized MemoryManager getInstance(Context context) {
        if (instance == null) {
            instance = new MemoryManager(context);
        }
        return instance;
    }

    public synchronized ConversationMemory getMemory() {
        if (cachedMemory == null) {
            loadMemory();
        }
        return cachedMemory;
    }

    public synchronized boolean hasMemory() {
        ConversationMemory mem = getMemory();
        return mem != null && !mem.isEmpty();
    }

    public synchronized void saveMemory(ConversationMemory memory) {
        if (memory == null) {
            clearMemory();
            return;
        }

        try {
            this.cachedMemory = memory;
            JSONObject json = memory.toJsonObject();
            preferences.edit().putString(KEY_CONVERSATION_MEMORY, json.toString()).apply();
            Log.d(TAG, "Conversation memory saved successfully.");
        } catch (Exception e) {
            Log.e(TAG, "Failed to save conversation memory", e);
        }
    }

    public synchronized void clearMemory() {
        this.cachedMemory = new ConversationMemory();
        preferences.edit().remove(KEY_CONVERSATION_MEMORY).apply();
        Log.d(TAG, "Conversation memory cleared.");
    }

    private void loadMemory() {
        String jsonStr = preferences.getString(KEY_CONVERSATION_MEMORY, null);
        if (jsonStr != null && !jsonStr.trim().isEmpty()) {
            try {
                JSONObject json = new JSONObject(jsonStr);
                this.cachedMemory = ConversationMemory.fromJsonObject(json);
            } catch (Exception e) {
                Log.e(TAG, "source=Memory parse error, falling back to default", e);
                this.cachedMemory = new ConversationMemory();
            }
        } else {
            this.cachedMemory = new ConversationMemory();
        }
    }

    /**
     * Trims memory to fit within the specified token budget.
     * Truncates summary and limits list sizes to prevent memory from growing unboundedly.
     *
     * @param maxTokens Maximum allowed tokens for the memory prompt text
     * @return true if trimming was performed
     */
    public synchronized boolean trimMemoryIfNeeded(int maxTokens) {
        ConversationMemory mem = getMemory();
        if (mem == null || mem.isEmpty()) return false;

        String promptText = mem.toPromptContextText();
        int currentTokens = (int) (promptText.length() * 1.25);

        if (currentTokens <= maxTokens) return false;

        Log.d(TAG, "Memory exceeds budget (" + currentTokens + " > " + maxTokens + "). Trimming...");

        // Step 1: Limit list sizes (keep most recent entries)
        int maxListSize = 5;
        trimList(mem.getPreferences(), maxListSize);
        trimList(mem.getGoals(), maxListSize);
        trimList(mem.getDecisions(), maxListSize);

        // Step 2: Truncate summary if still over budget
        promptText = mem.toPromptContextText();
        currentTokens = (int) (promptText.length() * 1.25);

        if (currentTokens > maxTokens && mem.getSummary() != null) {
            int maxSummaryChars = (int) (maxTokens / 1.25) - (promptText.length() - mem.getSummary().length());
            if (maxSummaryChars > 50) {
                mem.setSummary(mem.getSummary().substring(0, Math.min(mem.getSummary().length(), maxSummaryChars)));
            }
        }

        // Step 3: Further reduce list sizes if still over
        promptText = mem.toPromptContextText();
        currentTokens = (int) (promptText.length() * 1.25);
        if (currentTokens > maxTokens) {
            trimList(mem.getPreferences(), 3);
            trimList(mem.getGoals(), 3);
            trimList(mem.getDecisions(), 3);
        }

        saveMemory(mem);
        int finalTokens = (int) (mem.toPromptContextText().length() * 1.25);
        Log.d(TAG, "Memory trimmed: " + currentTokens + " -> " + finalTokens + " tokens");
        return true;
    }

    private void trimList(java.util.List<String> list, int maxSize) {
        if (list == null) return;
        while (list.size() > maxSize) {
            list.remove(0); // Remove oldest entries
        }
    }
}

