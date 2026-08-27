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
 * Manages chat session state, complete message history for UI, and coordinates context auto-compression with Gemini 3.7 Flash.
 */
public class GeminiChatManager {
    private static final String TAG = "GeminiChatManager";

    public interface ChatListener {
        void onMessageAdded(ChatMessage message);
        void onMessageUpdated(ChatMessage message);
        void onLoadingStateChanged(boolean isLoading);
        default void onRetryStateChanged(String retryMessage) {}
    }

    private final Context appContext;
    private final ApiKeyManager apiKeyManager;
    private final RecipeContextProvider contextProvider;
    private final MemoryManager memoryManager;
    private final GeminiClient geminiClient;
    private final ConversationCompressionManager compressionManager;

    private final List<ChatMessage> messageHistory = new ArrayList<>();
    private final List<ChatListener> listeners = new ArrayList<>();
    private boolean isLoading = false;

    public GeminiChatManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.apiKeyManager = ApiKeyManager.getInstance(appContext);
        this.contextProvider = new RecipeContextProvider(appContext);
        this.memoryManager = MemoryManager.getInstance(appContext);
        this.geminiClient = new GeminiClient();
        this.compressionManager = new ConversationCompressionManager(appContext, geminiClient, memoryManager);
        initWelcomeMessage();
    }

    public void addListener(ChatListener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(ChatListener listener) {
        listeners.remove(listener);
    }

    public List<ChatMessage> getMessageHistory() {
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
     * Initializes default welcome message with current recipe context summary.
     */
    public void initWelcomeMessage() {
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
        notifyMessageAdded(welcome);
    }

    /**
     * Sends a new user message to Gemini 3.7 Flash with auto-compressed context and recipe generation support.
     */
    public void sendMessage(String userText) {
        if (userText == null || userText.trim().isEmpty() || isLoading) {
            return;
        }

        String cleanText = userText.trim();
        // 1. Full message intact in UI history
        ChatMessage userMessage = new ChatMessage(ChatMessage.Sender.USER, cleanText);
        messageHistory.add(userMessage);
        notifyMessageAdded(userMessage);

        String apiKey = apiKeyManager.getApiKey();
        if (apiKey == null || apiKey.trim().isEmpty()) {
            ChatMessage errMessage = new ChatMessage(
                    ChatMessage.Sender.SYSTEM,
                    "Gemini APIキーが設定されていません。右上の設定アイコンからAPIキーを登録してください。",
                    true
            );
            messageHistory.add(errMessage);
            notifyMessageAdded(errMessage);
            return;
        }

        setLoading(true);
        notifyRetryState(null);

        // 2. Fetch fresh live recipe data from app
        TrainingRecipe currentRecipe = contextProvider.getCurrentRecipe();
        List<TrainingRecipe> allRecipes = contextProvider.getAllRecipes();

        // 3. Check tokens and prepare compressed hierarchical context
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

                                    messageHistory.add(aiMessage);
                                    notifyMessageAdded(aiMessage);
                                }

                                @Override
                                public void onError(String errorMessage) {
                                    setLoading(false);
                                    notifyRetryState(null);
                                    ChatMessage errMessage = new ChatMessage(ChatMessage.Sender.SYSTEM, errorMessage, true);
                                    messageHistory.add(errMessage);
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

    public void addSystemNotification(String text) {
        ChatMessage sysMsg = new ChatMessage(ChatMessage.Sender.SYSTEM, text);
        messageHistory.add(sysMsg);
        notifyMessageAdded(sysMsg);
    }

    public void notifyMessageUpdated(ChatMessage message) {
        for (ChatListener l : listeners) {
            l.onMessageUpdated(message);
        }
    }

    public void clearHistory() {
        messageHistory.clear();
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
