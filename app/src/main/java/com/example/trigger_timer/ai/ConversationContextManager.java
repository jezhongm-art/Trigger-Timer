package com.example.trigger_timer.ai;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.example.trigger_timer.ai.model.ConversationMemory;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Manages AI context construction separately from complete chat history.
 * Enforces token budgets to prevent context growth from causing API timeouts.
 *
 * Architecture:
 *   Complete Chat History (UI/persistence) ── always full, never trimmed
 *   AI Context (Gemini API)                ── budget-controlled, built on demand
 *
 * The AI Context is composed of:
 *   1. System Instruction (role, rules, output format)
 *   2. Long-term Memory (compressed past conversations)
 *   3. Recipe Context (current recipe, if applicable)
 *   4. Recent Conversation (token-budgeted recent messages)
 *   5. Current User Message
 */
public class ConversationContextManager {
    private static final String TAG = "ContextManager";
    private static final String PREFS_NAME = "conversation_context_prefs";
    private static final String KEY_COMPRESSED_COUNT = "compressed_message_count";

    // ─── Token Budget Constants (Single Source of Truth) ───
    /** Total maximum tokens for the entire AI input context. */
    public static final int MAX_CONTEXT_TOKENS = 10000;

    /** Maximum tokens for Long-term Memory inside system instruction. */
    public static final int MEMORY_MAX_TOKENS = 1500;

    /** Token budget for recent conversation turns in contents array. */
    public static final int RECENT_CONVERSATION_BUDGET = 5000;

    /** When uncompressed older messages exceed this, trigger deferred compression. */
    public static final int COMPRESSION_TRIGGER_TOKENS = 3000;

    /** Minimum number of uncompressed older messages before compression is considered. */
    public static final int MIN_UNCOMPRESSED_FOR_COMPRESSION = 6;

    /** Failure backoff duration (5 minutes) after compression fails. */
    public static final long COMPRESSION_FAILURE_BACKOFF_MS = 5 * 60 * 1000L;

    // ─── State ───
    private final SharedPreferences prefs;

    /** Number of messages from the start of history that are already represented in Memory. */
    private int compressedMessageCount;

    /** Flag to prevent concurrent compression executions. */
    private volatile boolean isCompressionPending = false;

    /** Timestamp of last compression failure to enforce backoff. */
    private long lastCompressionFailureTimestamp = 0L;

    private static ConversationContextManager instance;

    private ConversationContextManager(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.compressedMessageCount = prefs.getInt(KEY_COMPRESSED_COUNT, 0);
        Log.d(TAG, "Initialized: compressedMessageCount=" + compressedMessageCount);
    }

    // Visible for testing
    public ConversationContextManager() {
        this.prefs = null;
        this.compressedMessageCount = 0;
    }

    public static synchronized ConversationContextManager getInstance(Context context) {
        if (instance == null) {
            instance = new ConversationContextManager(context);
        }
        return instance;
    }

    // ─── Recent Conversation Selection (Token-Budgeted) ───

    /**
     * Selects recent conversation messages that fit within the token budget.
     * Only considers messages AFTER compressedMessageCount (already in Memory).
     * Scans from newest to oldest, stopping when budget is exceeded.
     *
     * @param completeHistory Full chat history (UI source of truth)
     * @return Token-budgeted subset of recent messages for Gemini contents
     */
    public List<ChatMessage> buildRecentConversation(List<ChatMessage> completeHistory) {
        return buildRecentConversation(completeHistory, RECENT_CONVERSATION_BUDGET);
    }

    /**
     * Selects recent conversation messages within a specified token budget.
     */
    public List<ChatMessage> buildRecentConversation(List<ChatMessage> completeHistory, int tokenBudget) {
        if (completeHistory == null || completeHistory.isEmpty()) {
            return new ArrayList<>();
        }

        // Clamp compressedMessageCount to valid range
        int safeCompressedCount = Math.min(compressedMessageCount, completeHistory.size());

        List<ChatMessage> selected = new ArrayList<>();
        int totalTokens = 0;

        // Scan from newest to oldest, starting after compressed messages
        for (int i = completeHistory.size() - 1; i >= safeCompressedCount; i--) {
            ChatMessage msg = completeHistory.get(i);

            // Skip system/error messages (not useful as API context)
            if (msg == null || msg.isError() || msg.getSender() == ChatMessage.Sender.SYSTEM) {
                continue;
            }

            String contextText = extractCleanContextText(msg);
            if (contextText.isEmpty()) continue;

            int msgTokens = estimateTokensForText(contextText);
            if (totalTokens + msgTokens > tokenBudget) {
                break; // Budget exceeded, stop adding
            }

            selected.add(0, msg); // Prepend to maintain chronological order
            totalTokens += msgTokens;
        }

        Log.d(TAG, "Recent conversation: selected=" + selected.size()
                + " messages, tokens=" + totalTokens
                + " (budget=" + tokenBudget + ")");
        return selected;
    }

    // ─── Compression Decision ───

    /**
     * Determines whether deferred compression should be triggered.
     * Based on token count of uncompressed older messages (not included in recent).
     */
    public boolean shouldTriggerCompression(List<ChatMessage> completeHistory) {
        if (isCompressionPending) {
            Log.d(TAG, "Compression already pending, skipping trigger check.");
            return false;
        }

        long elapsedSinceFailure = System.currentTimeMillis() - lastCompressionFailureTimestamp;
        if (lastCompressionFailureTimestamp > 0 && elapsedSinceFailure < COMPRESSION_FAILURE_BACKOFF_MS) {
            Log.d(TAG, "Compression suppressed due to failure backoff (" + (COMPRESSION_FAILURE_BACKOFF_MS - elapsedSinceFailure) / 1000 + "s remaining).");
            return false;
        }

        if (completeHistory == null || completeHistory.isEmpty()) {
            return false;
        }

        int safeCompressedCount = Math.min(compressedMessageCount, completeHistory.size());

        // Get recent messages (what will be sent as contents)
        List<ChatMessage> recentMessages = buildRecentConversation(completeHistory);
        int recentStartIndex = completeHistory.size() - countValidMessages(completeHistory, recentMessages.size());

        // Older uncompressed = messages between compressedMessageCount and recentStartIndex
        List<ChatMessage> olderUncompressed = new ArrayList<>();
        for (int i = safeCompressedCount; i < recentStartIndex; i++) {
            ChatMessage msg = completeHistory.get(i);
            if (msg != null && !msg.isError() && msg.getSender() != ChatMessage.Sender.SYSTEM) {
                olderUncompressed.add(msg);
            }
        }

        if (olderUncompressed.size() < MIN_UNCOMPRESSED_FOR_COMPRESSION) {
            return false;
        }

        int olderTokens = 0;
        for (ChatMessage msg : olderUncompressed) {
            olderTokens += estimateTokensForText(extractCleanContextText(msg));
        }

        boolean shouldCompress = olderTokens > COMPRESSION_TRIGGER_TOKENS;
        Log.d(TAG, "Compression check: olderUncompressed=" + olderUncompressed.size()
                + ", olderTokens=" + olderTokens
                + ", threshold=" + COMPRESSION_TRIGGER_TOKENS
                + ", shouldCompress=" + shouldCompress);
        return shouldCompress;
    }

    /**
     * Returns the list of messages that should be compressed into Memory.
     * These are uncompressed messages that are NOT part of the recent conversation.
     */
    public List<ChatMessage> getMessagesToCompress(List<ChatMessage> completeHistory) {
        if (completeHistory == null || completeHistory.isEmpty()) {
            return new ArrayList<>();
        }

        int safeCompressedCount = Math.min(compressedMessageCount, completeHistory.size());
        List<ChatMessage> recentMessages = buildRecentConversation(completeHistory);

        // Find where recent conversation starts in the full history
        int recentCount = recentMessages.size();
        int recentStartIndex = findRecentStartIndex(completeHistory, safeCompressedCount, recentCount);

        List<ChatMessage> toCompress = new ArrayList<>();
        for (int i = safeCompressedCount; i < recentStartIndex; i++) {
            ChatMessage msg = completeHistory.get(i);
            if (msg != null && !msg.isError() && msg.getSender() != ChatMessage.Sender.SYSTEM) {
                toCompress.add(msg);
            }
        }

        Log.d(TAG, "Messages to compress: " + toCompress.size()
                + " (from index " + safeCompressedCount + " to " + recentStartIndex + ")");
        return toCompress;
    }

    /**
     * Returns the new compressedMessageCount after compression of the given messages.
     */
    public int getNewCompressedCountAfter(List<ChatMessage> completeHistory) {
        int safeCompressedCount = Math.min(compressedMessageCount, completeHistory.size());
        List<ChatMessage> recentMessages = buildRecentConversation(completeHistory);
        int recentCount = recentMessages.size();
        return findRecentStartIndex(completeHistory, safeCompressedCount, recentCount);
    }

    // ─── State Management ───

    public void setCompressionPending(boolean pending) {
        this.isCompressionPending = pending;
    }

    public boolean isCompressionPending() {
        return isCompressionPending;
    }

    /**
     * Called after successful compression to update the compressed message count.
     */
    public void onCompressionComplete(int newCompressedCount) {
        this.compressedMessageCount = newCompressedCount;
        this.isCompressionPending = false;
        this.lastCompressionFailureTimestamp = 0L;
        if (prefs != null) {
            prefs.edit().putInt(KEY_COMPRESSED_COUNT, newCompressedCount).apply();
        }
        Log.d(TAG, "Compression complete: compressedMessageCount updated to " + newCompressedCount);
    }

    /**
     * Called when background compression fails to start backoff.
     */
    public void onCompressionFailed() {
        this.isCompressionPending = false;
        this.lastCompressionFailureTimestamp = System.currentTimeMillis();
        Log.w(TAG, "Compression failed. Entering backoff for " + (COMPRESSION_FAILURE_BACKOFF_MS / 1000) + " seconds.");
    }

    public long getLastCompressionFailureTimestamp() {
        return lastCompressionFailureTimestamp;
    }

    public void setLastCompressionFailureTimestamp(long timestamp) {
        this.lastCompressionFailureTimestamp = timestamp;
    }

    /**
     * Resets all context state. Called when user clears chat history.
     */
    public void resetState() {
        this.compressedMessageCount = 0;
        this.isCompressionPending = false;
        this.lastCompressionFailureTimestamp = 0L;
        if (prefs != null) {
            prefs.edit().putInt(KEY_COMPRESSED_COUNT, 0).apply();
        }
        Log.d(TAG, "Context state reset.");
    }

    public int getCompressedMessageCount() {
        return compressedMessageCount;
    }

    // ─── Text Extraction & Token Estimation ───

    /**
     * Extracts clean text from a ChatMessage for use in API context.
     * For AI messages that might contain JSON structured output wrappers,
     * extracts just the message body to reduce token waste.
     */
    public static String extractCleanContextText(ChatMessage msg) {
        if (msg == null || msg.getText() == null) return "";
        String text = msg.getText().trim();
        if (text.isEmpty()) return "";

        // For AI messages, attempt to extract "message" field from JSON wrapper
        if (msg.getSender() == ChatMessage.Sender.AI) {
            try {
                String cleaned = text;
                if (cleaned.startsWith("```json")) cleaned = cleaned.substring(7);
                else if (cleaned.startsWith("```")) cleaned = cleaned.substring(3);
                if (cleaned.endsWith("```")) cleaned = cleaned.substring(0, cleaned.length() - 3);
                cleaned = cleaned.trim();

                if (cleaned.startsWith("{") && cleaned.endsWith("}")) {
                    JSONObject json = new JSONObject(cleaned);
                    String message = json.optString("message", "");
                    if (!message.isEmpty()) {
                        return message;
                    }
                }
            } catch (Exception ignored) {
                // Not JSON, use original text
            }
        }

        return text;
    }

    /**
     * Estimates token count for a text string.
     * Japanese text: ~1.25 tokens per character.
     */
    public static int estimateTokensForText(String text) {
        if (text == null || text.isEmpty()) return 0;
        return (int) (text.length() * 1.25);
    }

    // ─── Debug Logging ───

    /**
     * Logs comprehensive context metrics for debugging.
     * Does NOT log message content or API keys.
     */
    public void logContextMetrics(List<ChatMessage> completeHistory,
                                  String systemInstruction,
                                  List<ChatMessage> recentMessages,
                                  String userMessage,
                                  boolean compressionTriggered) {
        int historyCount = (completeHistory != null) ? completeHistory.size() : 0;
        int recentCount = (recentMessages != null) ? recentMessages.size() : 0;
        int systemTokens = estimateTokensForText(systemInstruction);
        int userTokens = estimateTokensForText(userMessage);

        int recentTokens = 0;
        if (recentMessages != null) {
            for (ChatMessage msg : recentMessages) {
                recentTokens += estimateTokensForText(extractCleanContextText(msg));
            }
        }

        int totalEstimated = systemTokens + recentTokens + userTokens;

        Log.d(TAG, String.format(
                "[Gemini Context] historyCount=%d, compressedCount=%d, recentCount=%d, "
                        + "systemTokens=%d, recentTokens=%d, userTokens=%d, "
                        + "estimatedTotalTokens=%d (budget=%d), "
                        + "compressionTriggered=%b, compressionPending=%b",
                historyCount, compressedMessageCount, recentCount,
                systemTokens, recentTokens, userTokens,
                totalEstimated, MAX_CONTEXT_TOKENS,
                compressionTriggered, isCompressionPending
        ));
    }

    // ─── Internal Helpers ───

    /**
     * Finds the start index in completeHistory for the recent conversation window.
     * Scans backwards from the end, counting valid (non-error, non-system) messages.
     */
    private int findRecentStartIndex(List<ChatMessage> history, int minIndex, int recentValidCount) {
        int validFound = 0;
        for (int i = history.size() - 1; i >= minIndex; i--) {
            ChatMessage msg = history.get(i);
            if (msg != null && !msg.isError() && msg.getSender() != ChatMessage.Sender.SYSTEM) {
                validFound++;
                if (validFound >= recentValidCount) {
                    return i;
                }
            }
        }
        return minIndex;
    }

    /**
     * Counts valid messages from the end of history.
     */
    private int countValidMessages(List<ChatMessage> history, int targetCount) {
        int count = 0;
        int scanned = 0;
        for (int i = history.size() - 1; i >= 0 && count < targetCount; i--) {
            scanned++;
            ChatMessage msg = history.get(i);
            if (msg != null && !msg.isError() && msg.getSender() != ChatMessage.Sender.SYSTEM) {
                count++;
            }
        }
        return scanned;
    }
}
