package com.example.trigger_timer.ai;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.example.trigger_timer.ai.model.ConversationMemory;
import com.example.trigger_timer.model.TrainingRecipe;
import com.google.genai.types.Content;
import com.google.genai.types.Part;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Manages AI context construction separately from complete chat history.
 * Enforces token budgets to prevent context growth from causing API timeouts.
 *
 * Architecture:
 *   Complete Chat History (UI/persistence) ── always full, never trimmed
 *   AI Context (Gemini API)                ── single source of truth, budget-controlled
 *
 * The finalized AI Context is composed of:
 *   1. System Instruction (role, rules, output format, recipe context, nutrition context, memory)
 *   2. Selected/Current Recipe Context (compact representation when enabled)
 *   3. Scoped Nutrition Context (compact date-specific nutrition when enabled)
 *   4. Long-term Memory (compressed past conversations)
 *   5. Recent Conversation Turns (clean, deduplicated, bounded by budget, oldest dropped first)
 *   6. Current User Message (always preserved)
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

    /** Per-turn structural overhead estimate for role and Content object wrappers. */
    public static final int TURN_OVERHEAD_TOKENS = 4;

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

    // ─── Finalized Context Assembly (Phase 3 Single Source of Truth) ───

    /**
     * Builds the finalized, bounded, single-source-of-truth context for Gemini request.
     * Enforces explicit token budgets across all categories:
     * - System instructions (role, anti-hallucination rules, output format)
     * - Recipe context (when scoped)
     * - Nutrition context (when scoped)
     * - Long-term memory
     * - Recent conversation history (cleaned, deduplicated, oldest dropped first)
     * - Current user message (always preserved)
     *
     * Invariants:
     * 1. The exact content estimated here is pre-serialized into the returned FinalizedAiContext.
     * 2. Total estimated tokens will NOT exceed MAX_CONTEXT_TOKENS (10,000).
     * 3. No raw JSON wrappers or duplicate turns are leaked into GeminiClient.
     * 4. Full history in completeHistory remains completely untouched.
     */
    public FinalizedAiContext buildFinalizedContext(String systemInstruction,
                                                   List<ChatMessage> completeHistory,
                                                   String currentUserMessage,
                                                   ContextScope recipeScope,
                                                   TrainingRecipe targetRecipe,
                                                   NutritionScope nutritionScope,
                                                   String nutritionContextText,
                                                   ConversationMemory memory,
                                                   ChatActionMode actionMode) {
        FinalizedAiContext base = buildFinalizedContext(systemInstruction, completeHistory, currentUserMessage,
                recipeScope, targetRecipe, nutritionScope, nutritionContextText, memory);
        if (actionMode == null || actionMode == base.getChatActionMode()) {
            return base;
        }
        return new FinalizedAiContext(
                base.getSystemInstruction(),
                base.getBudgetedMessages(),
                base.getUserMessage(),
                base.getContents(),
                base.getEstimatedTokens(),
                base.getBreakdown(),
                base.getContextScope(),
                base.getNutritionScope(),
                actionMode
        );
    }

    public FinalizedAiContext buildFinalizedContext(String systemInstruction,
                                                   List<ChatMessage> completeHistory,
                                                   String currentUserMessage,
                                                   ContextScope recipeScope,
                                                   TrainingRecipe targetRecipe,
                                                   NutritionScope nutritionScope,
                                                   String nutritionContextText,
                                                   ConversationMemory memory) {

        String safeSystemInstruction = systemInstruction != null ? systemInstruction.trim() : "";
        String cleanUserMessage = currentUserMessage != null ? currentUserMessage.trim() : "";

        // 1. Calculate explicit category token estimates
        int systemInstructionTokens = estimateTokensForText(safeSystemInstruction);
        int userMessageTokens = estimateTokensForText(cleanUserMessage);

        int recipeTokens = (recipeScope != null && recipeScope != ContextScope.NONE && targetRecipe != null)
                ? estimateTokensForText(GeminiPromptBuilder.formatCompactRecipe(targetRecipe))
                : 0;

        int nutritionTokens = (nutritionScope != null && nutritionScope != NutritionScope.NONE && nutritionContextText != null)
                ? estimateTokensForText(nutritionContextText)
                : 0;

        int memoryTokens = (memory != null && !memory.isEmpty())
                ? estimateTokensForText(memory.toPromptContextText())
                : 0;

        // 2. Compute dynamic conversation history budget
        int mandatoryTokens = systemInstructionTokens + userMessageTokens + TURN_OVERHEAD_TOKENS;
        int availableForHistory = Math.max(0, MAX_CONTEXT_TOKENS - mandatoryTokens);
        int historyBudget = Math.min(RECENT_CONVERSATION_BUDGET, availableForHistory);

        // 3. Select recent conversation turns within historyBudget (oldest dropped first)
        List<ChatMessage> budgetedMessages = new ArrayList<>();
        int accumulatedHistoryTokens = 0;

        if (completeHistory != null && !completeHistory.isEmpty()) {
            int safeCompressedCount = Math.min(compressedMessageCount, completeHistory.size());

            // Check if trailing message in completeHistory is identical to currentUserMessage (e.g. retry scenario)
            int effectiveEndIndex = completeHistory.size() - 1;
            if (effectiveEndIndex >= 0) {
                ChatMessage lastMsg = completeHistory.get(effectiveEndIndex);
                if (lastMsg != null && lastMsg.getSender() == ChatMessage.Sender.USER
                        && cleanUserMessage.equals(extractCleanContextText(lastMsg).trim())) {
                    effectiveEndIndex--; // Do not duplicate current user message in history
                }
            }

            // Scan from newest to oldest up to safeCompressedCount
            for (int i = effectiveEndIndex; i >= safeCompressedCount; i--) {
                ChatMessage msg = completeHistory.get(i);
                if (msg == null || msg.isError() || msg.getSender() == ChatMessage.Sender.SYSTEM) {
                    continue;
                }

                String cleanTurnText = extractCleanContextText(msg);
                if (cleanTurnText.isEmpty()) {
                    continue;
                }

                int turnTokens = estimateTokensForText(cleanTurnText) + TURN_OVERHEAD_TOKENS;
                if (accumulatedHistoryTokens + turnTokens > historyBudget) {
                    break; // Budget reached, drop older messages
                }

                // Add at start to maintain chronological order
                budgetedMessages.add(0, msg);
                accumulatedHistoryTokens += turnTokens;
            }
        }

        // 4. Build finalized SDK Content turns using clean text
        List<Content> contents = buildContentListInternal(budgetedMessages, cleanUserMessage);

        // 5. Compute exact final payload tokens across the finalized Content objects
        int finalTurnsTokens = 0;
        for (Content c : contents) {
            finalTurnsTokens += TURN_OVERHEAD_TOKENS;
            for (Part p : c.parts().orElse(Collections.emptyList())) {
                finalTurnsTokens += estimateTokensForText(p.text().orElse(""));
            }
        }
        int totalEstimatedTokens = systemInstructionTokens + finalTurnsTokens;

        // 6. Deterministic safety bounding: if total still exceeds MAX_CONTEXT_TOKENS, drop oldest turns
        while (totalEstimatedTokens > MAX_CONTEXT_TOKENS && !budgetedMessages.isEmpty()) {
            budgetedMessages.remove(0);
            contents = buildContentListInternal(budgetedMessages, cleanUserMessage);
            finalTurnsTokens = 0;
            for (Content c : contents) {
                finalTurnsTokens += TURN_OVERHEAD_TOKENS;
                for (Part p : c.parts().orElse(Collections.emptyList())) {
                    finalTurnsTokens += estimateTokensForText(p.text().orElse(""));
                }
            }
            totalEstimatedTokens = systemInstructionTokens + finalTurnsTokens;
        }

        int historyTokens = 0;
        for (ChatMessage m : budgetedMessages) {
            historyTokens += estimateTokensForText(extractCleanContextText(m));
        }

        TokenBudgetBreakdown breakdown = new TokenBudgetBreakdown(
                systemInstructionTokens,
                recipeTokens,
                nutritionTokens,
                memoryTokens,
                historyTokens,
                userMessageTokens,
                TURN_OVERHEAD_TOKENS * contents.size(),
                totalEstimatedTokens,
                MAX_CONTEXT_TOKENS
        );

        Log.d(TAG, "Finalized context: total=" + totalEstimatedTokens + "/" + MAX_CONTEXT_TOKENS
                + " (system=" + systemInstructionTokens + ", hist=" + historyTokens + ", user=" + userMessageTokens + ")");

        return new FinalizedAiContext(
                safeSystemInstruction,
                budgetedMessages,
                cleanUserMessage,
                contents,
                totalEstimatedTokens,
                breakdown,
                recipeScope != null ? recipeScope : ContextScope.NONE,
                nutritionScope != null ? nutritionScope : NutritionScope.NONE,
                ChatActionMode.OFF
        );
    }

    public FinalizedAiContext buildFinalizedContext(String systemInstruction,
                                                   List<ChatMessage> completeHistory,
                                                   String currentUserMessage) {
        return buildFinalizedContext(systemInstruction, completeHistory, currentUserMessage,
                ContextScope.NONE, null, NutritionScope.NONE, null, null);
    }

    /**
     * Builds Google GenAI SDK Content objects using clean message text.
     * Prevents consecutive identical roles and guarantees clean turn serialization.
     */
    private static List<Content> buildContentListInternal(List<ChatMessage> history, String newUserMessage) {
        List<Content> contents = new ArrayList<>();

        if (history != null) {
            String lastRole = null;
            for (ChatMessage msg : history) {
                if (msg == null || msg.isError()) continue;

                String text = extractCleanContextText(msg);
                if (text.isEmpty()) continue;

                String role = (msg.getSender() == ChatMessage.Sender.USER) ? "user" : "model";

                if (contents.isEmpty() && !"user".equals(role)) {
                    continue; // First turn in GenAI conversation must be user
                }

                if (role.equals(lastRole)) {
                    Content prev = contents.get(contents.size() - 1);
                    List<Part> combinedParts = new ArrayList<>(prev.parts().orElse(Collections.emptyList()));
                    combinedParts.add(Part.fromText("\n" + text));
                    contents.set(contents.size() - 1, Content.builder().role(role).parts(combinedParts).build());
                } else {
                    contents.add(Content.builder()
                            .role(role)
                            .parts(Collections.singletonList(Part.fromText(text)))
                            .build());
                    lastRole = role;
                }
            }
        }

        if (newUserMessage != null && !newUserMessage.trim().isEmpty()) {
            String cleanUser = newUserMessage.trim();
            if (!contents.isEmpty() && "user".equals(contents.get(contents.size() - 1).role().orElse(""))) {
                Content prev = contents.get(contents.size() - 1);
                List<Part> combinedParts = new ArrayList<>(prev.parts().orElse(Collections.emptyList()));
                combinedParts.add(Part.fromText("\n" + cleanUser));
                contents.set(contents.size() - 1, Content.builder().role("user").parts(combinedParts).build());
            } else {
                contents.add(Content.builder()
                        .role("user")
                        .parts(Collections.singletonList(Part.fromText(cleanUser)))
                        .build());
            }
        }

        if (contents.isEmpty()) {
            contents.add(Content.builder()
                    .role("user")
                    .parts(Collections.singletonList(Part.fromText("こんにちは")))
                    .build());
        }

        return contents;
    }

    // ─── Recent Conversation Selection (Backward Compatible) ───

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

        int safeCompressedCount = Math.min(compressedMessageCount, completeHistory.size());

        List<ChatMessage> selected = new ArrayList<>();
        int totalTokens = 0;

        for (int i = completeHistory.size() - 1; i >= safeCompressedCount; i--) {
            ChatMessage msg = completeHistory.get(i);

            if (msg == null || msg.isError() || msg.getSender() == ChatMessage.Sender.SYSTEM) {
                continue;
            }

            String contextText = extractCleanContextText(msg);
            if (contextText.isEmpty()) continue;

            int msgTokens = estimateTokensForText(contextText);
            if (totalTokens + msgTokens > tokenBudget) {
                break;
            }

            selected.add(0, msg);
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

        List<ChatMessage> recentMessages = buildRecentConversation(completeHistory);
        int recentStartIndex = completeHistory.size() - countValidMessages(completeHistory, recentMessages.size());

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

    public void onCompressionComplete(int newCompressedCount) {
        this.compressedMessageCount = newCompressedCount;
        this.isCompressionPending = false;
        this.lastCompressionFailureTimestamp = 0L;
        if (prefs != null) {
            prefs.edit().putInt(KEY_COMPRESSED_COUNT, newCompressedCount).apply();
        }
        Log.d(TAG, "Compression complete: compressedMessageCount updated to " + newCompressedCount);
    }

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

    /**
     * Keeps compressedMessageCount aligned after a single message is removed from history.
     * Deleting inside the compressed prefix shifts the boundary left by one.
     */
    public synchronized void onMessageDeletedAt(int deletedIndex, int remainingHistorySize) {
        if (deletedIndex < 0) return;
        int newCount = this.compressedMessageCount;
        if (deletedIndex < newCount) {
            newCount = Math.max(0, newCount - 1);
        }
        if (newCount > remainingHistorySize) {
            newCount = Math.max(0, remainingHistorySize);
        }
        if (newCount != this.compressedMessageCount) {
            this.compressedMessageCount = newCount;
            if (prefs != null) {
                prefs.edit().putInt(KEY_COMPRESSED_COUNT, newCount).apply();
            }
            Log.d(TAG, "Adjusted compressedMessageCount after deletion at index="
                    + deletedIndex + " -> " + newCount);
        }
    }

    // ─── Text Extraction & Token Estimation ───

    /**
     * Extracts clean text from a ChatMessage for use in API context.
     * For AI messages that might contain JSON structured output wrappers,
     * extracts just the message body to reduce token waste and avoid leaking raw JSON into prompts.
     */
    public static String extractCleanContextText(ChatMessage msg) {
        if (msg == null || msg.getText() == null) return "";
        String text = msg.getText().trim();
        if (text.isEmpty()) return "";

        // For AI messages, attempt to extract "message" or "reply" from JSON wrapper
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
                    if (message.isEmpty()) message = json.optString("reply", "");
                    if (message.isEmpty()) message = json.optString("text", "");
                    if (message.isEmpty()) message = json.optString("description", "");
                    if (message.isEmpty()) {
                        String title = json.optString("name", json.optString("title", ""));
                        if (!title.isEmpty()) {
                            message = "「" + title + "」を作成しました。";
                        }
                    }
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
     * Estimates token count for a text string deterministically.
     * Japanese text: ~1.25 tokens per character.
     * English/code: ~0.75-1.25 tokens per character.
     */
    public static int estimateTokensForText(String text) {
        if (text == null || text.isEmpty()) return 0;
        return (int) Math.ceil(text.length() * 1.25);
    }

    // ─── Debug Logging ───

    public void logContextMetrics(List<ChatMessage> completeHistory,
                                  FinalizedAiContext finalizedContext,
                                  boolean compressionTriggered) {
        if (finalizedContext == null) return;
        TokenBudgetBreakdown b = finalizedContext.getBreakdown();
        int historyCount = (completeHistory != null) ? completeHistory.size() : 0;
        int budgetedCount = finalizedContext.getBudgetedMessages().size();

        Log.d(TAG, String.format(
                "[Gemini Context Breakdown] totalHistory=%d, compressedCount=%d, budgetedTurns=%d, "
                        + "totalEstimatedTokens=%d/%d, withinBudget=%b, "
                        + "systemTokens=%d, recipeTokens=%d, nutritionTokens=%d, memoryTokens=%d, "
                        + "historyTokens=%d, userTokens=%d, compressionTriggered=%b, compressionPending=%b",
                historyCount, compressedMessageCount, budgetedCount,
                finalizedContext.getEstimatedTokens(), MAX_CONTEXT_TOKENS, finalizedContext.isWithinBudget(),
                b != null ? b.getSystemInstructionTokens() : 0,
                b != null ? b.getRecipeTokens() : 0,
                b != null ? b.getNutritionTokens() : 0,
                b != null ? b.getMemoryTokens() : 0,
                b != null ? b.getHistoryTokens() : 0,
                b != null ? b.getUserMessageTokens() : 0,
                compressionTriggered, isCompressionPending
        ));
    }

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
