package com.example.trigger_timer.ai;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.example.trigger_timer.ai.model.ConversationMemory;
import com.example.trigger_timer.manager.ApiKeyManager;
import com.example.trigger_timer.model.TrainingRecipe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Manages chat session state, persistent message history, ContextScope switching, and coordinates auto-compression with Gemini 3.7 Flash.
 * Implements Singleton pattern to ensure a Single Source of Truth across Activity lifecycles.
 * Guarantees immediate main-thread dispatching for zero-latency user message rendering and timeout recovery.
 */
public class GeminiChatManager {
    private static final String TAG = "GeminiChatManager";
    private static final String PREFS_NAME = "gemini_chat_prefs";
    private static final String KEY_CONTEXT_SCOPE = "key_context_scope";

    public interface ChatListener {
        void onMessageAdded(ChatMessage message);
        void onMessageUpdated(ChatMessage message);
        void onLoadingStateChanged(boolean isLoading);
        default void onRetryStateChanged(String retryMessage) {}
        default void onContextScopeChanged(ContextScope scope) {}
    }

    private static GeminiChatManager instance;

    private final Context appContext;
    private final SharedPreferences chatPrefs;
    private final ApiKeyManager apiKeyManager;
    private final RecipeContextProvider contextProvider;
    private final MemoryManager memoryManager;
    private final ChatHistoryRepository historyRepository;
    private final GeminiClient geminiClient;
    private final ConversationCompressionManager compressionManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final List<ChatMessage> messageHistory = new ArrayList<>();
    private final List<ChatListener> listeners = new ArrayList<>();
    private boolean isLoading = false;
    private ContextScope contextScope = ContextScope.CURRENT_RECIPE;

    private GeminiChatManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.chatPrefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.apiKeyManager = ApiKeyManager.getInstance(appContext);
        this.contextProvider = new RecipeContextProvider(appContext);
        this.memoryManager = MemoryManager.getInstance(appContext);
        this.historyRepository = ChatHistoryRepository.getInstance(appContext);
        this.geminiClient = new GeminiClient();
        this.compressionManager = new ConversationCompressionManager(appContext, geminiClient, memoryManager);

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
        try {
            this.contextScope = ContextScope.valueOf(saved);
        } catch (Exception e) {
            this.contextScope = ContextScope.CURRENT_RECIPE;
        }
    }

    public synchronized ContextScope getContextScope() {
        return contextScope;
    }

    public synchronized void setContextScope(ContextScope scope) {
        if (scope == null || this.contextScope == scope) return;
        this.contextScope = scope;
        chatPrefs.edit().putString(KEY_CONTEXT_SCOPE, scope.name()).apply();
        Log.d(TAG, "ContextScope updated to: " + scope.name());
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
     * Initializes default welcome message with current recipe context summary and persists it.
     */
    public synchronized void initWelcomeMessage() {
        if (!messageHistory.isEmpty()) return;

        TrainingRecipe currentRecipe = contextProvider.getCurrentRecipe();
        List<TrainingRecipe> allRecipes = contextProvider.getAllRecipes();
        int allCount = allRecipes != null ? allRecipes.size() : 0;

        StringBuilder sb = new StringBuilder();
        sb.append("こんにちは！Trigger TimerのAIアシスタントです（Gemini 3.7 Flash連携）。\n\n");
        if (currentRecipe != null) {
            sb.append("現在「").append(currentRecipe.getName()).append("」のレシピ情報（")
                    .append(currentRecipe.getExercises().size()).append("種目 / ")
                    .append(currentRecipe.getTotalSets()).append("セット）を参照可能です。\n");
        }
        if (allCount > 1) {
            sb.append("上部の参照範囲から「すべてのレシピ (全").append(allCount).append("件)」に切り替えると、全メニューの比較や総合的な相談も行えます。\n\n");
        } else {
            sb.append("\n");
        }
        sb.append("「今日のメニューを教えて」等の質問はもちろん、「背中のトレーニングを作って。懸垂3セット2分休憩、ダンベルロウ3セット1分半」のように依頼すると、新しいトレーニングレシピを自動生成してアプリに追加することもできます。");

        ChatMessage welcome = new ChatMessage(ChatMessage.Sender.AI, sb.toString());
        messageHistory.add(welcome);
        historyRepository.saveHistory(messageHistory);
        notifyMessageAdded(welcome);
    }

    /**
     * Sends a new user message to Gemini 3.7 Flash with immediate persistence, instant UI dispatch, and timeout recovery.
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

        // Fetch fresh live recipe data from app
        TrainingRecipe currentRecipe = contextProvider.getCurrentRecipe();
        List<TrainingRecipe> allRecipes = contextProvider.getAllRecipes();
        ContextScope activeScope = this.contextScope;

        // Prepare compressed context using pastHistory
        String baseSystemInstruction = GeminiPromptBuilder.buildSystemInstruction(
                activeScope,
                currentRecipe,
                allRecipes,
                memoryManager.getMemory()
        );

        compressionManager.prepareContextForSending(
                apiKey,
                baseSystemInstruction,
                Collections.unmodifiableList(pastHistory),
                cleanText,
                (finalRecentPastMessages, activeMemory) -> {
                    String finalSystemInstruction = GeminiPromptBuilder.buildSystemInstruction(
                            activeScope,
                            currentRecipe,
                            allRecipes,
                            activeMemory
                    );

                    geminiClient.generateChatContent(
                            apiKey,
                            finalSystemInstruction,
                            finalRecentPastMessages,
                            cleanText,
                            new GeminiClient.GeminiCallback() {
                                @Override
                                public void onSuccess(String responseText) {
                                    setLoading(false);
                                    notifyRetryState(null);

                                    // Parse structured output for chat vs recipe creation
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
                                        // Immediately persist AI response
                                        historyRepository.saveHistory(messageHistory);
                                    }
                                    notifyMessageAdded(aiMessage);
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
                            }
                    );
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

    public synchronized void clearHistory() {
        messageHistory.clear();
        historyRepository.clearHistory();
        memoryManager.clearMemory();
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

    private void notifyMessageAdded(ChatMessage message) {
        mainHandler.post(() -> {
            for (ChatListener l : listeners) {
                l.onMessageAdded(message);
            }
        });
    }

    private void notifyRetryState(String message) {
        mainHandler.post(() -> {
            for (ChatListener l : listeners) {
                l.onRetryStateChanged(message);
            }
        });
    }

    private void notifyHistoryReload() {
        mainHandler.post(() -> {
            for (ChatListener l : listeners) {
                l.onContextScopeChanged(contextScope);
            }
        });
    }
}
