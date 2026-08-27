package com.example.trigger_timer.ai;

import android.content.Context;
import android.util.Log;

import com.example.trigger_timer.ai.model.ConversationMemory;

import java.util.ArrayList;
import java.util.List;

/**
 * Manages token threshold checks, history splitting, and dedicated conversation compression.
 * Inspired by Google Gemini CLI's ChatCompressionService, tailored for Android/Java.
 */
public class ConversationCompressionManager {
    private static final String TAG = "CompressionManager";

    // Configurable Thresholds
    public static final int COMPRESSION_THRESHOLD_TOKENS = 2500; // Trigger compression well before limits
    public static final int TARGET_RECENT_MESSAGES_COUNT = 4;     // Keep recent 4 messages intact
    public static final int MIN_MESSAGES_FOR_COMPRESSION = 6;     // Don't compress if fewer than 6 messages

    private final Context appContext;
    private final GeminiClient geminiClient;
    private final MemoryManager memoryManager;

    // Compression performance metrics (for debug / verification)
    private int lastOriginalTokens = 0;
    private int lastCompressedTokens = 0;
    private double lastReductionRate = 0.0;

    public interface CompressionCheckCallback {
        void onReady(List<ChatMessage> finalRecentMessages, ConversationMemory currentMemory);
    }

    public ConversationCompressionManager(Context context, GeminiClient geminiClient, MemoryManager memoryManager) {
        this.appContext = context.getApplicationContext();
        this.geminiClient = geminiClient;
        this.memoryManager = memoryManager;
    }

    /**
     * Checks if conversation context exceeds token threshold. If exceeded, compresses older history into ConversationMemory.
     * Always completes via callback with the final recent messages to send and the active memory context.
     */
    public void prepareContextForSending(String apiKey,
                                         String systemInstruction,
                                         List<ChatMessage> fullMessageHistory,
                                         String newUserMessage,
                                         CompressionCheckCallback callback) {

        if (fullMessageHistory == null || fullMessageHistory.size() <= MIN_MESSAGES_FOR_COMPRESSION) {
            // Short history, no compression needed
            List<ChatMessage> recent = extractRecentMessages(fullMessageHistory, TARGET_RECENT_MESSAGES_COUNT);
            callback.onReady(recent, memoryManager.getMemory());
            return;
        }

        // 1. Check actual token count via countTokens API
        geminiClient.countTokens(apiKey, systemInstruction, fullMessageHistory, newUserMessage, new GeminiClient.TokenCountCallback() {
            @Override
            public void onSuccess(int totalTokens) {
                Log.d(TAG, "Current total input tokens=" + totalTokens + ", threshold=" + COMPRESSION_THRESHOLD_TOKENS);

                if (totalTokens <= COMPRESSION_THRESHOLD_TOKENS) {
                    // Under threshold, use recent messages + existing memory
                    List<ChatMessage> recent = extractRecentMessages(fullMessageHistory, TARGET_RECENT_MESSAGES_COUNT);
                    callback.onReady(recent, memoryManager.getMemory());
                } else {
                    // Over threshold! Execute compression on older messages
                    Log.d(TAG, "Token threshold exceeded. Triggering conversation auto-compression.");
                    executeCompression(apiKey, fullMessageHistory, callback);
                }
            }

            @Override
            public void onError(String errorMessage) {
                Log.w(TAG, "countTokens failed (" + errorMessage + "). Using fallback message count heuristic.");
                // Fallback heuristic based on message count
                if (fullMessageHistory.size() > 10) {
                    executeCompression(apiKey, fullMessageHistory, callback);
                } else {
                    List<ChatMessage> recent = extractRecentMessages(fullMessageHistory, TARGET_RECENT_MESSAGES_COUNT);
                    callback.onReady(recent, memoryManager.getMemory());
                }
            }
        });
    }

    private void executeCompression(String apiKey,
                                    List<ChatMessage> fullMessageHistory,
                                    CompressionCheckCallback callback) {

        int totalCount = fullMessageHistory.size();
        int splitIndex = Math.max(0, totalCount - TARGET_RECENT_MESSAGES_COUNT);

        List<ChatMessage> olderMessages = new ArrayList<>(fullMessageHistory.subList(0, splitIndex));
        List<ChatMessage> recentMessages = new ArrayList<>(fullMessageHistory.subList(splitIndex, totalCount));

        String olderHistoryText = formatMessagesToPlainText(olderMessages);
        ConversationMemory existingMem = memoryManager.getMemory();

        geminiClient.compressConversation(apiKey, olderHistoryText, existingMem, new GeminiClient.CompressionCallback() {
            @Override
            public void onSuccess(ConversationMemory compressedMemory, int originalTokens, int compressedTokens) {
                // Update long-term memory
                memoryManager.saveMemory(compressedMemory);

                lastOriginalTokens = originalTokens;
                lastCompressedTokens = compressedTokens;
                lastReductionRate = (originalTokens > 0)
                        ? ((double) (originalTokens - compressedTokens) / originalTokens) * 100.0
                        : 0.0;

                Log.d(TAG, String.format("Compression stats: origTokens=%d, compTokens=%d, reduction=%.1f%%",
                        originalTokens, compressedTokens, lastReductionRate));

                callback.onReady(recentMessages, compressedMemory);
            }

            @Override
            public void onError(String errorMessage) {
                Log.w(TAG, "Compression API failed (" + errorMessage + "). Falling back to existing memory without crashing.");
                // Fallback: safely proceed with recent messages and existing memory
                callback.onReady(recentMessages, memoryManager.getMemory());
            }
        });
    }

    private List<ChatMessage> extractRecentMessages(List<ChatMessage> fullHistory, int maxRecentCount) {
        if (fullHistory == null || fullHistory.isEmpty()) {
            return new ArrayList<>();
        }
        int start = Math.max(0, fullHistory.size() - maxRecentCount);
        return new ArrayList<>(fullHistory.subList(start, fullHistory.size()));
    }

    private String formatMessagesToPlainText(List<ChatMessage> messages) {
        StringBuilder sb = new StringBuilder();
        for (ChatMessage m : messages) {
            if (m.isError()) continue;
            String senderName = (m.getSender() == ChatMessage.Sender.USER) ? "User" : "AI";
            sb.append(senderName).append(": ").append(m.getText()).append("\n");
        }
        return sb.toString();
    }

    public int getLastOriginalTokens() {
        return lastOriginalTokens;
    }

    public int getLastCompressedTokens() {
        return lastCompressedTokens;
    }

    public double getLastReductionRate() {
        return lastReductionRate;
    }
}
