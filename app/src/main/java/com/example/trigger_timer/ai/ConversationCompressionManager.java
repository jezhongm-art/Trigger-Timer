package com.example.trigger_timer.ai;

import android.content.Context;
import android.util.Log;

import com.example.trigger_timer.ai.model.ConversationMemory;

import java.util.List;

/**
 * Simplified compression manager focused solely on executing compression API calls.
 * Context building and compression decision logic has been moved to ConversationContextManager.
 *
 * Responsibilities:
 * - Format messages into plain text for compression
 * - Execute compression via GeminiClient
 * - Validate and return compressed memory
 */
public class ConversationCompressionManager {
    private static final String TAG = "CompressionManager";

    private final Context appContext;
    private final GeminiClient geminiClient;
    private final MemoryManager memoryManager;

    // Compression performance metrics (for debug / verification)
    private int lastOriginalTokens = 0;
    private int lastCompressedTokens = 0;
    private double lastReductionRate = 0.0;

    public interface CompressionCallback {
        void onSuccess(ConversationMemory compressedMemory, int originalTokens, int compressedTokens);
        void onError(String errorMessage);
    }

    public ConversationCompressionManager(Context context, GeminiClient geminiClient, MemoryManager memoryManager) {
        this.appContext = context.getApplicationContext();
        this.geminiClient = geminiClient;
        this.memoryManager = memoryManager;
    }

    /**
     * Executes compression of the given messages into long-term memory.
     * Merges with existing memory and enforces memory size limits.
     *
     * This method is called asynchronously AFTER a successful chat response,
     * not during the chat request flow, to prevent double API calls.
     *
     * @param apiKey        Gemini API key
     * @param messagesToCompress Messages to compress (older, non-recent messages)
     * @param callback      Compression result callback
     */
    public void executeCompression(String apiKey,
                                   List<ChatMessage> messagesToCompress,
                                   CompressionCallback callback) {

        if (messagesToCompress == null || messagesToCompress.isEmpty()) {
            Log.d(TAG, "No messages to compress, skipping.");
            if (callback != null) {
                callback.onError("No messages to compress");
            }
            return;
        }

        try {
            String olderHistoryText = formatMessagesToPlainText(messagesToCompress);
            ConversationMemory existingMem = memoryManager.getMemory();

            Log.d(TAG, "Starting compression: messages=" + messagesToCompress.size()
                    + ", historyTextLength=" + olderHistoryText.length());

            geminiClient.compressConversation(apiKey, olderHistoryText, existingMem,
                    new GeminiClient.CompressionCallback() {
                        @Override
                        public void onSuccess(ConversationMemory compressedMemory, int originalTokens, int compressedTokens) {
                            try {
                                // Save compressed memory
                                memoryManager.saveMemory(compressedMemory);

                                // Enforce memory size limit
                                memoryManager.trimMemoryIfNeeded(ConversationContextManager.MEMORY_MAX_TOKENS);

                                lastOriginalTokens = originalTokens;
                                lastCompressedTokens = compressedTokens;
                                lastReductionRate = (originalTokens > 0)
                                        ? ((double) (originalTokens - compressedTokens) / originalTokens) * 100.0
                                        : 0.0;

                                Log.d(TAG, String.format(
                                        "Compression complete: origTokens=%d, compTokens=%d, reduction=%.1f%%",
                                        originalTokens, compressedTokens, lastReductionRate));

                                if (callback != null) {
                                    callback.onSuccess(compressedMemory, originalTokens, compressedTokens);
                                }
                            } catch (Exception e) {
                                Log.e(TAG, "Error saving compressed memory", e);
                                if (callback != null) {
                                    callback.onError("Failed to process compression result: " + e.getMessage());
                                }
                            }
                        }

                        @Override
                        public void onError(String errorMessage) {
                            Log.w(TAG, "Compression API failed: " + errorMessage);
                            if (callback != null) {
                                callback.onError(errorMessage);
                            }
                        }
                    });
        } catch (Exception e) {
            Log.e(TAG, "Unexpected error in executeCompression", e);
            if (callback != null) {
                callback.onError("Compression preparation failed: " + e.getMessage());
            }
        }
    }

    /**
     * Formats messages into plain text for the compression prompt.
     * Uses clean context text extraction to avoid sending JSON wrappers.
     */
    private String formatMessagesToPlainText(List<ChatMessage> messages) {
        StringBuilder sb = new StringBuilder();
        for (ChatMessage m : messages) {
            if (m == null || m.isError()) continue;
            String senderName = (m.getSender() == ChatMessage.Sender.USER) ? "User" : "AI";
            String text = ConversationContextManager.extractCleanContextText(m);
            if (!text.isEmpty()) {
                sb.append(senderName).append(": ").append(text).append("\n");
            }
        }
        return sb.toString();
    }

    /**
     * Estimates token count locally without network latency.
     * Japanese text: approximately 1.25 tokens per character.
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
