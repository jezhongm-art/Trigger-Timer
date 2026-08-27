package com.example.trigger_timer.ai;

import android.content.Context;
import android.util.Log;

import com.example.trigger_timer.ai.model.ConversationMemory;
import com.example.trigger_timer.manager.ApiKeyManager;
import com.example.trigger_timer.model.TrainingRecipe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Manages chat session state, complete persistent message history for UI, and coordinates context auto-compression with Gemini 3.7 Flash.
 * Implements Singleton pattern to ensure a Single Source of Truth across Activity lifecycles.
 */
public class GeminiChatManager {
    private static final String TAG = "GeminiChatManager";

    public interface ChatListener {
        void onMessageAdded(ChatMessage message);
        void onMessageUpdated(ChatMessage message);
        void onLoadingStateChanged(boolean isLoading);
        default void onRetryStateChanged(String retryMessage) {}
    }

    private static GeminiChatManager instance;

    private final Context appContext;
    private final ApiKeyManager apiKeyManager;
    private final RecipeContextProvider contextProvider;
    private final MemoryManager memoryManager;
    private final ChatHistoryRepository historyRepository;
    private final GeminiClient geminiClient;
    private final ConversationCompressionManager compressionManager;

    private final List<ChatMessage> messageHistory = new ArrayList<>();
    private final List<ChatListener> listeners = new ArrayList<>();
    private boolean isLoading = false;

    private GeminiChatManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.apiKeyManager = ApiKeyManager.getInstance(appContext);
        this.contextProvider = new RecipeContextProvider(appContext);
        this.memoryManager = MemoryManager.getInstance(appContext);
        this.historyRepository = ChatHistoryRepository.getInstance(appContext);
        this.geminiClient = new GeminiClient();
        this.compressionManager = new ConversationCompressionManager(appContext, geminiClient, memoryManager);

        loadPersistentHistory();
    }

    public static synchronized GeminiChatManager getInstance(Context context) {
        if (instance == null) {
            instance = new GeminiChatManager(context);
        }
        return instance;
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

    public void addListener(ChatListener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(ChatListener listener) {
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
        StringBuilder sb = new StringBuilder();
        sb.append("こんにちは！Trigger TimerのAIアシスタントです（Gemini 3.7 Flash連携）。\n\n");
        if (currentRecipe != null) {
            sb.append("現在「").append(currentRecipe.getName()).append("」のレシピ情報（")
                    .append(currentRecipe.getExercises().size()).append("種目）を把握しています。\n\n");
        } else {
            sb.append("保存されているトレーニングレシピの内容を把握して質問にお答えします。\n\n");
        }
        sb.append("「今日のメニューを教えて」等の質問はもちろん、「背中のトレーニングを作って。懸垂3セット2分休憩、ダンベルロウ3セット1分半」のように依頼すると、新しいトレーニングレシピを自動生成してアプリに追加することもできます。");

        ChatMessage welcome = new ChatMessage(ChatMessage.Sender.AI, sb.toString());
        messageHistory.add(welcome);
        historyRepository.saveHistory(messageHistory);
        notifyMessageAdded(welcome);
    }

    /**
     * Sends a new user message to Gemini 3.7 Flash with immediate persistence, auto-compressed context, and retry handling.
     */
    public synchronized void sendMessage(String userText) {
        if (userText == null || userText.trim().isEmpty() || isLoading) {
            return;
        }

        String cleanText = userText.trim();

        // 1. Immediately persist User Message to Single Source of Truth
        ChatMessage userMessage = new ChatMessage(ChatMessage.Sender.USER, cleanText);
        messageHistory.add(userMessage);
        historyRepository.saveHistory(messageHistory);
        notifyMessageAdded(userMessage);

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

        // 2. Fetch fresh live recipe data from app
        TrainingRecipe currentRecipe = contextProvider.getCurrentRecipe();
        List<TrainingRecipe> allRecipes = contextProvider.getAllRecipes();

        // 3. Prepare compressed context for API transmission without modifying full persistent messageHistory
        String baseSystemInstruction = GeminiPromptBuilder.buildSystemInstruction(
                currentRecipe,
                allRecipes,
                memoryManager.getMemory()
        );

        compressionManager.prepareContextForSending(
                apiKey,
                baseSystemInstruction,
                Collections.unmodifiableList(messageHistory),
                cleanText,
                (finalRecentMessages, activeMemory) -> {
                    String finalSystemInstruction = GeminiPromptBuilder.buildSystemInstruction(
                            currentRecipe,
                            allRecipes,
                            activeMemory
                    );

                    geminiClient.generateChatContent(
                            apiKey,
                            finalSystemInstruction,
                            finalRecentMessages,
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
        for (ChatListener l : listeners) {
            l.onMessageUpdated(message);
        }
    }

    public synchronized void clearHistory() {
        messageHistory.clear();
        historyRepository.clearHistory();
        memoryManager.clearMemory();
        initWelcomeMessage();
    }

    private void setLoading(boolean loading) {
        this.isLoading = loading;
        for (ChatListener l : listeners) {
            l.onLoadingStateChanged(loading);
        }
    }

    private void notifyMessageAdded(ChatMessage message) {
        for (ChatListener l : listeners) {
            l.onMessageAdded(message);
        }
    }

    private void notifyRetryState(String message) {
        for (ChatListener l : listeners) {
            l.onRetryStateChanged(message);
        }
    }
}
