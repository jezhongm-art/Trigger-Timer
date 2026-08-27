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
}
