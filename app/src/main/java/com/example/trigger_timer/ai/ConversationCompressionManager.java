package com.example.trigger_timer.ai;

import android.content.Context;
import android.util.Log;

import com.example.trigger_timer.ai.model.ConversationMemory;

import java.util.ArrayList;
import java.util.List;

/**
 * Manages token threshold estimation, history splitting, and dedicated conversation compression.
 * Leverages Gemini 3.7 Flash's 1M input token capability by relaxing compression limits,
 * preserving natural conversational nuance across long multi-turn sessions.
 */
public class ConversationCompressionManager {
    private static final String TAG = "CompressionManager";

    // Relaxed Thresholds for Gemini 3.7 Flash
    public static final int COMPRESSION_THRESHOLD_TOKENS = 16000; // Keep up to 16,000 tokens uncompressed
    public static final int TARGET_RECENT_MESSAGES_COUNT = 16;     // Keep recent 16 messages intact
    public static final int MIN_MESSAGES_FOR_COMPRESSION = 20;     // Do not compress if fewer than 20 messages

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
     * Estimates token count locally without network latency.
     * If under threshold (typical case), immediately (0ms) provides recent messages without extra API calls.
     * Only invokes background compression API if history genuinely exceeds threshold.
     */
    public void prepareContextForSending(String apiKey,
                                         String systemInstruction,
                                         List<ChatMessage> pastMessageHistory,
                                         String newUserMessage,
                                         CompressionCheckCallback callback) {

        if (callback == null) return;

        if (pastMessageHistory == null || pastMessageHistory.size() <= MIN_MESSAGES_FOR_COMPRESSION) {
            // History is under message threshold, keep all recent messages intact
            List<ChatMessage> recent = extractRecentMessages(pastMessageHistory, TARGET_RECENT_MESSAGES_COUNT);
            callback.onReady(recent, memoryManager.getMemory());
            return;
        }

        // Local token estimation (0ms, no network roundtrip)
        int estimatedTokens = estimateTokens(systemInstruction, pastMessageHistory, newUserMessage);
        Log.d(TAG, "Local estimated tokens: " + estimatedTokens + " (threshold=" + COMPRESSION_THRESHOLD_TOKENS + ")");

        if (estimatedTokens <= COMPRESSION_THRESHOLD_TOKENS) {
            // Under threshold, immediately proceed with recent messages and active memory
            List<ChatMessage> recent = extractRecentMessages(pastMessageHistory, TARGET_RECENT_MESSAGES_COUNT);
            callback.onReady(recent, memoryManager.getMemory());
        } else {
            // Over threshold! Execute compression on older messages
            Log.d(TAG, "Token threshold exceeded (" + estimatedTokens + " > " + COMPRESSION_THRESHOLD_TOKENS + "). Triggering background conversation auto-compression.");
            executeCompression(apiKey, pastMessageHistory, callback);
        }
    }

    /**
     * High accuracy local token estimator for Japanese/English text (approx 1.25 tokens per character/word).
     */
    public static int estimateTokens(String systemInstruction, List<ChatMessage> history, String userMsg) {
        int totalChars = 0;
        if (systemInstruction != null) totalChars += systemInstruction.length();
        if (userMsg != null) totalChars += userMsg.length();
        if (history != null) {
            for (ChatMessage m : history) {
                if (m != null && m.getText() != null) {
                    totalChars += m.getText().length();
                }
            }
        }
        return (int) (totalChars * 1.25);
    }

    private void executeCompression(String apiKey,
                                    List<ChatMessage> pastMessageHistory,
                                    CompressionCheckCallback callback) {

        int totalCount = pastMessageHistory.size();
        int splitIndex = Math.max(0, totalCount - TARGET_RECENT_MESSAGES_COUNT);

        List<ChatMessage> olderMessages = new ArrayList<>(pastMessageHistory.subList(0, splitIndex));
        List<ChatMessage> recentMessages = new ArrayList<>(pastMessageHistory.subList(splitIndex, totalCount));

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
                callback.onReady(recentMessages, memoryManager.getMemory());
            }
        });
    }

    private List<ChatMessage> extractRecentMessages(List<ChatMessage> history, int maxRecentCount) {
        if (history == null || history.isEmpty()) {
            return new ArrayList<>();
        }
        int start = Math.max(0, history.size() - maxRecentCount);
        return new ArrayList<>(history.subList(start, history.size()));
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
