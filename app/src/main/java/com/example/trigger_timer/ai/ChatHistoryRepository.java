package com.example.trigger_timer.ai;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Repository for persistent storage and retrieval of complete chat message history.
 * Serves as the Single Source of Truth for the UI chat logs.
 */
public class ChatHistoryRepository {
    private static final String TAG = "ChatHistoryRepository";
    private static final String PREF_NAME = "gemini_chat_history_prefs";
    private static final String KEY_CHAT_MESSAGES_JSON = "chat_messages_json";

    private static ChatHistoryRepository instance;
    private final SharedPreferences preferences;

    private ChatHistoryRepository(Context context) {
        this.preferences = context.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public static synchronized ChatHistoryRepository getInstance(Context context) {
        if (instance == null) {
            instance = new ChatHistoryRepository(context);
        }
        return instance;
    }

    /**
     * Persists the entire list of chat messages to SharedPreferences immediately.
     */
    public synchronized void saveHistory(List<ChatMessage> messages) {
        if (messages == null) {
            clearHistory();
            return;
        }

        try {
            JSONArray arr = new JSONArray();
            for (ChatMessage msg : messages) {
                if (msg != null) {
                    arr.put(msg.toJsonObject());
                }
            }
            preferences.edit().putString(KEY_CHAT_MESSAGES_JSON, arr.toString()).commit();
            Log.d(TAG, "Chat history saved successfully (count=" + messages.size() + ").");
        } catch (Exception e) {
            Log.e(TAG, "Failed to save chat history to SharedPreferences", e);
        }
    }

    /**
     * Loads the saved list of chat messages from SharedPreferences.
     */
    public synchronized List<ChatMessage> loadHistory() {
        List<ChatMessage> list = new ArrayList<>();
        String jsonStr = preferences.getString(KEY_CHAT_MESSAGES_JSON, null);

        if (jsonStr == null || jsonStr.trim().isEmpty()) {
            return list;
        }

        try {
            JSONArray arr = new JSONArray(jsonStr);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.getJSONObject(i);
                ChatMessage msg = ChatMessage.fromJsonObject(obj);
                if (msg != null) {
                    list.add(msg);
                }
            }
            Log.d(TAG, "source=ChatHistory loaded successfully (count=" + list.size() + ").");
        } catch (Exception e) {
            Log.e(TAG, "source=ChatHistory parse error, falling back to empty list", e);
        }

        return list;
    }

    /**
     * Clears all persisted chat messages.
     */
    public synchronized void clearHistory() {
        preferences.edit().remove(KEY_CHAT_MESSAGES_JSON).commit();
        Log.d(TAG, "Chat history cleared from SharedPreferences.");
    }
}
