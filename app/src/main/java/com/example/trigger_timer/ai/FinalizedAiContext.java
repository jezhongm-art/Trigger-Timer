package com.example.trigger_timer.ai;

import com.google.genai.types.Content;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Immutable Single Source of Truth for the finalized Gemini AI request context.
 *
 * Guarantees:
 * 1. The content evaluated during budget calculation is the EXACT content passed to Gemini.
 * 2. Pre-serializes SDK Content objects using clean, deduplicated turns to prevent GeminiClient
 *    from re-discovering, re-serializing, or re-expanding history.
 * 3. Bounded deterministically by ConversationContextManager.MAX_CONTEXT_TOKENS.
 */
public class FinalizedAiContext {

    private final String systemInstruction;
    private final List<ChatMessage> budgetedMessages;
    private final String userMessage;
    private final List<Content> contents;
    private final int estimatedTokens;
    private final TokenBudgetBreakdown breakdown;
    private final ContextScope contextScope;
    private final NutritionScope nutritionScope;
    private final ChatActionMode chatActionMode;

    public FinalizedAiContext(String systemInstruction,
                              List<ChatMessage> budgetedMessages,
                              String userMessage,
                              List<Content> contents,
                              int estimatedTokens,
                              TokenBudgetBreakdown breakdown,
                              ContextScope contextScope,
                              NutritionScope nutritionScope) {
        this(systemInstruction, budgetedMessages, userMessage, contents, estimatedTokens, breakdown,
                contextScope, nutritionScope, ChatActionMode.OFF);
    }

    public FinalizedAiContext(String systemInstruction,
                              List<ChatMessage> budgetedMessages,
                              String userMessage,
                              List<Content> contents,
                              int estimatedTokens,
                              TokenBudgetBreakdown breakdown,
                              ContextScope contextScope,
                              NutritionScope nutritionScope,
                              ChatActionMode chatActionMode) {
        this.systemInstruction = systemInstruction != null ? systemInstruction : "";
        this.budgetedMessages = budgetedMessages != null
                ? Collections.unmodifiableList(new ArrayList<>(budgetedMessages))
                : Collections.emptyList();
        this.userMessage = userMessage != null ? userMessage : "";
        this.contents = contents != null
                ? Collections.unmodifiableList(new ArrayList<>(contents))
                : Collections.emptyList();
        this.estimatedTokens = estimatedTokens;
        this.breakdown = breakdown;
        this.contextScope = contextScope != null ? contextScope : ContextScope.NONE;
        this.nutritionScope = nutritionScope != null ? nutritionScope : NutritionScope.NONE;
        this.chatActionMode = chatActionMode != null ? chatActionMode : ChatActionMode.OFF;
    }

    public String getSystemInstruction() {
        return systemInstruction;
    }

    public List<ChatMessage> getBudgetedMessages() {
        return budgetedMessages;
    }

    public String getUserMessage() {
        return userMessage;
    }

    public List<Content> getContents() {
        return contents;
    }

    public int getEstimatedTokens() {
        return estimatedTokens;
    }

    public TokenBudgetBreakdown getBreakdown() {
        return breakdown;
    }

    public ContextScope getContextScope() {
        return contextScope;
    }

    public NutritionScope getNutritionScope() {
        return nutritionScope;
    }

    public ChatActionMode getChatActionMode() {
        return chatActionMode;
    }

    public boolean isWithinBudget() {
        return breakdown != null ? breakdown.isWithinBudget() : (estimatedTokens <= ConversationContextManager.MAX_CONTEXT_TOKENS);
    }
}
