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
 * Manages chat session state, complete message history for UI, and coordinates context auto-compression.
 */
public class GeminiChatManager {
    private static final String TAG = "GeminiChatManager";

    public interface ChatListener {
        void onMessageAdded(ChatMessage message);
        void onLoadingStateChanged(boolean isLoading);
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
        sb.append("こんにちは！Trigger TimerのAIアシスタントです。\n\n");
        if (currentRecipe != null) {
            sb.append("現在「").append(currentRecipe.getName()).append("」のレシピ情報（")
                    .append(currentRecipe.getExercises().size()).append("種目）を把握しています。\n\n");
        } else {
            sb.append("保存されているトレーニングレシピの内容を把握して質問にお答えします。\n\n");
        }
        sb.append("「今日のメニューを教えて」「懸垂のセット間休憩は何分？」「一番インターバルが長い種目は？」など、何でもお気軽に相談してください。");

        ChatMessage welcome = new ChatMessage(ChatMessage.Sender.AI, sb.toString());
        messageHistory.add(welcome);
        notifyMessageAdded(welcome);
    }

    /**
     * Sends a new user message to Gemini with auto-compressed hierarchical context.
     */
    public void sendMessage(String userText) {
        if (userText == null || userText.trim().isEmpty() || isLoading) {
            return;
        }

        String cleanText = userText.trim();
        // 1. UI history keeps full message intact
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
                    // Rebuild prompt with finalized memory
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
                                    ChatMessage aiMessage = new ChatMessage(ChatMessage.Sender.AI, responseText);
                                    messageHistory.add(aiMessage);
                                    notifyMessageAdded(aiMessage);
                                }

                                @Override
                                public void onError(String errorMessage) {
                                    setLoading(false);
                                    ChatMessage errMessage = new ChatMessage(ChatMessage.Sender.SYSTEM, errorMessage, true);
                                    messageHistory.add(errMessage);
                                    notifyMessageAdded(errMessage);
                                }
                            }
                    );
                }
        );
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
}
