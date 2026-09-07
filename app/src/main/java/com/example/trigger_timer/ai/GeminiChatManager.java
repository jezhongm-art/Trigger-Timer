package com.example.trigger_timer.ai;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.example.trigger_timer.manager.ApiKeyManager;
import com.example.trigger_timer.manager.RecipeManager;
import com.example.trigger_timer.model.TrainingRecipe;

import java.util.ArrayList;
import java.util.List;

/**
 * High-performance state manager and Single Source of Truth for Gemini AI Chat.
 *
 * Architecture (post-refactor):
 *   Complete Chat History (messageHistory) ── UI display & persistence, never trimmed
 *   AI Context (built on demand)           ── token-budgeted, controlled by ConversationContextManager
 *
 * Supports three distinct reference modes:
 * 1. NONE: Zero recipe data injected (general fitness Q&A).
 * 2. CURRENT_RECIPE: Injects only the currently active training recipe.
 * 3. SELECTED_RECIPE: Injects only the single recipe explicitly chosen by user.
 */
public class GeminiChatManager {
    private static final String TAG = "GeminiChatManager";
    private static final String PREFS_NAME = "gemini_chat_prefs";
    private static final String KEY_CONTEXT_SCOPE = "context_scope";
    private static final String KEY_SELECTED_RECIPE_ID = "ai_selected_recipe_id";

    public interface ChatListener {
        void onMessageAdded(ChatMessage message);
        void onMessageUpdated(ChatMessage message);
        void onLoadingStateChanged(boolean isLoading);
        void onHistoryReloaded();
        void onRetryStateChanged(String retryMessage);
        void onContextScopeChanged(ContextScope scope);
    }

    private static GeminiChatManager instance;
    private final Context appContext;
    private final SharedPreferences chatPrefs;
    private final ApiKeyManager apiKeyManager;
    private final RecipeContextProvider contextProvider;
    private final RecipeManager recipeManager;
    private final MemoryManager memoryManager;
    private final ChatHistoryRepository historyRepository;
    private final GeminiClient geminiClient;
    private final ConversationCompressionManager compressionManager;
    private final ConversationContextManager contextManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final List<ChatMessage> messageHistory = new ArrayList<>();
    private final List<ChatListener> listeners = new ArrayList<>();
    private boolean isLoading = false;
    private ContextScope contextScope = ContextScope.CURRENT_RECIPE;
    private String selectedRecipeId = null;

    private GeminiChatManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.chatPrefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.apiKeyManager = ApiKeyManager.getInstance(appContext);
        this.contextProvider = new RecipeContextProvider(appContext);
        this.recipeManager = RecipeManager.getInstance(appContext);
        this.memoryManager = MemoryManager.getInstance(appContext);
        this.historyRepository = ChatHistoryRepository.getInstance(appContext);
        this.geminiClient = new GeminiClient();
        this.compressionManager = new ConversationCompressionManager(appContext, geminiClient, memoryManager);
        this.contextManager = ConversationContextManager.getInstance(appContext);

        loadSavedScope();
        loadPersistentHistory();
    }

    public static synchronized GeminiChatManager getInstance(Context context) {
        if (instance == null) {
            instance = new GeminiChatManager(context);
        }
        return instance;
    }

    private void loadSavedScope() {
        String saved = chatPrefs.getString(KEY_CONTEXT_SCOPE, ContextScope.CURRENT_RECIPE.name());
        this.selectedRecipeId = chatPrefs.getString(KEY_SELECTED_RECIPE_ID, null);
        try {
            this.contextScope = ContextScope.valueOf(saved);
        } catch (Exception e) {
            this.contextScope = ContextScope.CURRENT_RECIPE;
        }

        // Validate selected recipe existence
        if (contextScope == ContextScope.SELECTED_RECIPE) {
            if (selectedRecipeId == null || recipeManager.getRecipeById(selectedRecipeId) == null) {
                this.contextScope = ContextScope.NONE;
                this.selectedRecipeId = null;
            }
        }
    }

    public synchronized ContextScope getContextScope() {
        return contextScope;
    }

    public synchronized void setContextScope(ContextScope scope) {
        if (scope == null) return;
        this.contextScope = scope;
        chatPrefs.edit().putString(KEY_CONTEXT_SCOPE, scope.name()).apply();
        Log.d(TAG, "ContextScope updated to: " + scope.name());
        notifyScopeChanged(scope);
    }

    public synchronized String getSelectedRecipeId() {
        return selectedRecipeId;
    }

    public synchronized TrainingRecipe getSelectedRecipe() {
        if (selectedRecipeId != null) {
            TrainingRecipe r = recipeManager.getRecipeById(selectedRecipeId);
            if (r != null) {
                return r;
            }
        }
        return null;
    }

    public synchronized void setSelectedRecipe(String recipeId) {
        this.selectedRecipeId = recipeId;
        this.contextScope = ContextScope.SELECTED_RECIPE;
        chatPrefs.edit()
                .putString(KEY_CONTEXT_SCOPE, ContextScope.SELECTED_RECIPE.name())
                .putString(KEY_SELECTED_RECIPE_ID, recipeId)
                .apply();
        Log.d(TAG, "Selected recipe set to id=" + recipeId);
        notifyScopeChanged(ContextScope.SELECTED_RECIPE);
    }

    private void notifyScopeChanged(ContextScope scope) {
        mainHandler.post(() -> {
            for (ChatListener l : listeners) {
                l.onContextScopeChanged(scope);
            }
        });
    }

    private synchronized void loadPersistentHistory() {
        messageHistory.clear();
        List<ChatMessage> saved = historyRepository.loadHistory();
        if (saved != null && !saved.isEmpty()) {
            messageHistory.addAll(saved);
            Log.d(TAG, "Restored " + messageHistory.size() + " messages from ChatHistoryRepository.");
        } else {
            initWelcomeMessage();
        }
    }

    public synchronized void addListener(ChatListener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public synchronized void removeListener(ChatListener listener) {
        listeners.remove(listener);
    }

    public synchronized List<ChatMessage> getMessageHistory() {
        return new ArrayList<>(messageHistory);
    }

    public boolean isLoading() {
        return isLoading;
    }

    public boolean hasApiKey() {
        return apiKeyManager.hasApiKey();
    }

    public ConversationCompressionManager getCompressionManager() {
        return compressionManager;
    }

    /**
     * Initializes default welcome message and persists it.
     */
    public synchronized void initWelcomeMessage() {
        if (!messageHistory.isEmpty()) return;

        StringBuilder sb = new StringBuilder();
        sb.append("こんにちは！Trigger TimerのAIアシスタントです（Gemini 3.8 Flash連携）。\n\n");
        sb.append("筋トレ理論、フォーム、休養、栄養などの一般的な相談はもちろん、メニューの提案や既存レシピの確認・解説も行えます。\n\n");
        sb.append("上部の参照切り替えから「参照しない（一般会話）」「現在のレシピ」「レシピを選択」を切り替えることができます。\n");
        sb.append("「背中のトレーニングを作って。懸垂3セット2分休憩、ダンベルロウ3セット1分半」のように依頼すると、新しいトレーニングレシピを自動生成してアプリに追加することも可能です。");

        ChatMessage welcome = new ChatMessage(ChatMessage.Sender.AI, sb.toString());
        messageHistory.add(welcome);
        historyRepository.saveHistory(messageHistory);
        notifyMessageAdded(welcome);
    }

    /**
     * Sends a new user message to Gemini 3.8 Flash.
     *
     * Flow:
     * 1. Persist user message to complete history immediately (UI instant)
     * 2. Build AI context from ConversationContextManager (0ms, no API call)
     * 3. Send Chat API (1 call)
     * 4. On success: persist AI response, check if deferred compression needed
     */
    public synchronized void sendMessage(String userText) {
        if (userText == null || userText.trim().isEmpty() || isLoading) {
            return;
        }

        String cleanText = userText.trim();

        // 1. Capture snapshot of past conversation history BEFORE adding current user message
        List<ChatMessage> pastHistory = new ArrayList<>(messageHistory);

        // 2. Immediately persist User Message to Single Source of Truth and dispatch to UI (0ms)
        ChatMessage userMessage = new ChatMessage(ChatMessage.Sender.USER, cleanText);
        messageHistory.add(userMessage);
        historyRepository.saveHistory(messageHistory);
        notifyMessageAdded(userMessage);

        executeApiTransmission(cleanText, pastHistory, false);
    }

    /**
     * Retries sending a previous message without duplicating the user message bubble in the history.
     */
    public synchronized void retryMessage(String originalUserText) {
        if (originalUserText == null || originalUserText.trim().isEmpty() || isLoading) {
            return;
        }

        String cleanText = originalUserText.trim();

        // Remove the trailing error message if any
        if (!messageHistory.isEmpty()) {
            ChatMessage last = messageHistory.get(messageHistory.size() - 1);
            if (last.isError()) {
                messageHistory.remove(messageHistory.size() - 1);
                historyRepository.saveHistory(messageHistory);
                notifyHistoryReload();
            }
        }

        List<ChatMessage> pastHistory = new ArrayList<>(messageHistory);
        executeApiTransmission(cleanText, pastHistory, true);
    }

    /**
     * Core API transmission with new architecture:
     * - Context is built by ConversationContextManager (token-budgeted, no API call)
     * - Chat API is always exactly 1 call
     * - Compression is deferred to background after successful chat response
     */
    private synchronized void executeApiTransmission(String cleanText, List<ChatMessage> pastHistory, boolean isRetry) {
        String apiKey = apiKeyManager.getApiKey();
        if (apiKey == null || apiKey.trim().isEmpty()) {
            ChatMessage errMessage = new ChatMessage(
                    ChatMessage.Sender.SYSTEM,
                    "Gemini APIキーが設定されていません。右上の設定アイコンからAPIキーを登録してください。",
                    true
            );
            messageHistory.add(errMessage);
            historyRepository.saveHistory(messageHistory);
            notifyMessageAdded(errMessage);
            return;
        }

        setLoading(true);
        notifyRetryState(null);

        // ─── Determine target recipe based on mode ───
        ContextScope activeScope = this.contextScope;
        TrainingRecipe targetRecipe = null;

        if (activeScope == ContextScope.CURRENT_RECIPE) {
            targetRecipe = contextProvider.getCurrentRecipe();
        } else if (activeScope == ContextScope.SELECTED_RECIPE) {
            targetRecipe = getSelectedRecipe();
            if (targetRecipe == null) {
                // Recipe was deleted -> Fallback to NONE safely
                activeScope = ContextScope.NONE;
                setContextScope(ContextScope.NONE);
            }
        } else {
            // Mode: NONE -> Do not fetch recipes, keep targetRecipe null
            targetRecipe = null;
        }

        // ─── Build AI Context (0ms, no API call) ───

        // 1. Select recent conversation messages (token-budgeted)
        List<ChatMessage> recentMessages = contextManager.buildRecentConversation(pastHistory);

        // 2. Check if user intends to create/generate a workout recipe
        boolean isRecipeRequest = GeminiPromptBuilder.isRecipeCreationRequest(cleanText);

        // 3. Build system instruction (separate for normal chat vs recipe structured output)
        String systemInstruction = isRecipeRequest
                ? GeminiPromptBuilder.buildRecipeGenerationInstruction(activeScope, targetRecipe, memoryManager.getMemory())
                : GeminiPromptBuilder.buildSystemInstruction(activeScope, targetRecipe, memoryManager.getMemory());

        // 4. Log context metrics
        contextManager.logContextMetrics(
                pastHistory, systemInstruction, recentMessages, cleanText, false);

        // ─── Send Chat / Recipe API (exactly 1 call) ───
        final ContextScope finalScope = activeScope;
        final String finalApiKey = apiKey;

        GeminiClient.GeminiCallback apiCallback = new GeminiClient.GeminiCallback() {
            @Override
            public void onSuccess(String responseText) {
                setLoading(false);
                notifyRetryState(null);

                // Parse response (plain text for normal chat, Structured JSON for recipe creation)
                GeminiResponseParser.ParsedResponse parsed = GeminiResponseParser.parse(responseText);

                ChatMessage aiMessage;
                if (parsed.hasProposedRecipe()) {
                    aiMessage = new ChatMessage(
                            ChatMessage.Sender.AI,
                            parsed.getMessageText().isEmpty() ? "新しいトレーニングレシピを生成しました。" : parsed.getMessageText(),
                            parsed.getProposedRecipe()
                    );
                } else {
                    aiMessage = new ChatMessage(ChatMessage.Sender.AI, parsed.getMessageText());
                }

                synchronized (GeminiChatManager.this) {
                    messageHistory.add(aiMessage);
                    // Immediately persist AI response to complete history
                    historyRepository.saveHistory(messageHistory);
                }
                notifyMessageAdded(aiMessage);

                // ─── Deferred Compression Check ───
                // After successful chat, check if compression should be triggered
                // This runs in background and does NOT block the current chat flow
                triggerDeferredCompressionIfNeeded(finalApiKey);
            }

            @Override
            public void onError(String errorMessage) {
                setLoading(false);
                notifyRetryState(null);
                ChatMessage errMessage = new ChatMessage(ChatMessage.Sender.SYSTEM, errorMessage, true);
                errMessage.setRetryable(true);
                errMessage.setRetryUserText(cleanText);

                synchronized (GeminiChatManager.this) {
                    messageHistory.add(errMessage);
                    historyRepository.saveHistory(messageHistory);
                }
                notifyMessageAdded(errMessage);
            }

            @Override
            public void onRetry(int attempt, int maxRetries, long delayMs) {
                String retryMsg = "Geminiへの接続が一時的に混雑しています。再接続しています... (試行 " + attempt + "/" + maxRetries + ")";
                notifyRetryState(retryMsg);
            }
        };

        if (isRecipeRequest) {
            geminiClient.generateRecipeContent(
                    apiKey,
                    systemInstruction,
                    recentMessages,
                    cleanText,
                    apiCallback
            );
        } else {
            geminiClient.generateChatContent(
                    apiKey,
                    systemInstruction,
                    recentMessages,
                    cleanText,
                    apiCallback
            );
        }
    }

    /**
     * Triggers deferred compression in background if needed.
     * Runs AFTER a successful chat response, not during it.
     * This ensures the user always gets their chat response immediately (1 API call),
     * and compression happens asynchronously for future messages to reuse.
     */
    private void triggerDeferredCompressionIfNeeded(String apiKey) {
        List<ChatMessage> currentHistory;
        synchronized (this) {
            currentHistory = new ArrayList<>(messageHistory);
        }

        if (!contextManager.shouldTriggerCompression(currentHistory)) {
            return;
        }

        contextManager.setCompressionPending(true);
        Log.d(TAG, "Deferred compression triggered (background, non-blocking).");

        List<ChatMessage> messagesToCompress = contextManager.getMessagesToCompress(currentHistory);
        int newCompressedCount = contextManager.getNewCompressedCountAfter(currentHistory);

        compressionManager.executeCompression(
                apiKey,
                messagesToCompress,
                new ConversationCompressionManager.CompressionCallback() {
                    @Override
                    public void onSuccess(com.example.trigger_timer.ai.model.ConversationMemory compressedMemory,
                                          int originalTokens, int compressedTokens) {
                        contextManager.onCompressionComplete(newCompressedCount);
                        Log.d(TAG, String.format(
                                "Deferred compression success: compressedCount=%d, origTokens=%d, compTokens=%d",
                                newCompressedCount, originalTokens, compressedTokens));
                    }

                    @Override
                    public void onError(String errorMessage) {
                        contextManager.setCompressionPending(false);
                        Log.w(TAG, "Deferred compression failed (non-critical): " + errorMessage);
                        // Compression failure is non-fatal; next chat will retry if needed
                    }
                }
        );
    }

    public synchronized void addSystemNotification(String text) {
        ChatMessage sysMsg = new ChatMessage(ChatMessage.Sender.SYSTEM, text);
        messageHistory.add(sysMsg);
        historyRepository.saveHistory(messageHistory);
        notifyMessageAdded(sysMsg);
    }

    public synchronized void notifyMessageUpdated(ChatMessage message) {
        historyRepository.saveHistory(messageHistory);
        mainHandler.post(() -> {
            for (ChatListener l : listeners) {
                l.onMessageUpdated(message);
            }
        });
    }

    /**
     * Clears complete history, memory, and context state.
     * Ensures no stale context is sent to Gemini after reset.
     */
    public synchronized void clearHistory() {
        messageHistory.clear();
        historyRepository.clearHistory();
        memoryManager.clearMemory();
        contextManager.resetState();  // Reset compression tracking
        initWelcomeMessage();
        notifyHistoryReload();
    }

    private void setLoading(boolean loading) {
        this.isLoading = loading;
        mainHandler.post(() -> {
            for (ChatListener l : listeners) {
                l.onLoadingStateChanged(loading);
            }
        });
    }

    private void notifyRetryState(String retryMessage) {
        mainHandler.post(() -> {
            for (ChatListener l : listeners) {
                l.onRetryStateChanged(retryMessage);
            }
        });
    }

    private void notifyMessageAdded(ChatMessage message) {
        mainHandler.post(() -> {
            for (ChatListener l : listeners) {
                l.onMessageAdded(message);
            }
        });
    }

    private void notifyHistoryReload() {
        mainHandler.post(() -> {
            for (ChatListener l : listeners) {
                l.onHistoryReloaded();
            }
        });
    }
}
