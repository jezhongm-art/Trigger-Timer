package com.example.trigger_timer.ai;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Repository for persistent storage and retrieval of complete chat message history.
 * Performs all heavy JSON serialization and disk I/O asynchronously off the Main Thread.
 */
public class ChatHistoryRepository {
    private static final String TAG = "ChatHistoryRepository";
    private static final String PREF_NAME = "gemini_chat_history_prefs";
    private static final String KEY_CHAT_MESSAGES_JSON = "chat_messages_json";

    private static ChatHistoryRepository instance;
    private final SharedPreferences preferences;
    private final Context appContext;
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

    private ChatHistoryRepository(Context context) {
        this.appContext = context.getApplicationContext();
        this.preferences = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public static synchronized ChatHistoryRepository getInstance(Context context) {
        if (instance == null) {
            instance = new ChatHistoryRepository(context);
        }
        return instance;
    }

    /**
     * Persists the entire list of chat messages asynchronously to prevent blocking the Main Thread.
     */
    public void saveHistory(List<ChatMessage> messages) {
        if (messages == null) {
            clearHistory();
            return;
        }

        // Take immutable snapshot of list for background serialization
        final List<ChatMessage> snapshot = new ArrayList<>(messages);

        ioExecutor.execute(() -> writeHistory(snapshot));
    }

    /** Serializes and writes history; must run on ioExecutor. */
    private void writeHistory(List<ChatMessage> snapshot) {
        try {
            JSONArray arr = new JSONArray();
            for (ChatMessage msg : snapshot) {
                if (msg != null) {
                    arr.put(msg.toJsonObject());
                }
            }
            preferences.edit().putString(KEY_CHAT_MESSAGES_JSON, arr.toString()).apply();
            Log.d(TAG, "Chat history saved asynchronously (count=" + snapshot.size() + ").");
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

        migrateLegacyImagesAsync(list);
        return list;
    }

    /**
     * Moves legacy inline Base64 images into files/chat_images/ and re-saves the slimmed history.
     */
    private void migrateLegacyImagesAsync(List<ChatMessage> list) {
        final List<ChatMessage> legacy = new ArrayList<>();
        for (ChatMessage msg : list) {
            if (msg.getImageFilePath() == null && msg.getImageBase64() != null && !msg.getImageBase64().isEmpty()) {
                legacy.add(msg);
            }
        }
        if (legacy.isEmpty()) return;

        ioExecutor.execute(() -> {
            int migrated = 0;
            for (ChatMessage msg : legacy) {
                byte[] bytes = ChatImageStorage.decodeBase64(msg.getImageBase64());
                String path = ChatImageStorage.saveJpeg(appContext, msg.getId(), bytes);
                if (path != null) {
                    msg.setImageFilePath(path);
                    msg.setImageBase64(null);
                    migrated++;
                }
            }
            if (migrated > 0) {
                Log.d(TAG, "Migrated " + migrated + " legacy Base64 chat images to files.");
                // Write inline: this task is queued before any later save, so newer history is never overwritten
                writeHistory(new ArrayList<>(list));
            }
        });
    }

    /**
     * Clears all persisted chat messages asynchronously.
     */
    public void clearHistory() {
        ioExecutor.execute(() -> {
            preferences.edit().remove(KEY_CHAT_MESSAGES_JSON).apply();
            ChatImageStorage.clearAllImages(appContext);
            Log.d(TAG, "Chat history cleared from SharedPreferences.");
        });
    }
}
