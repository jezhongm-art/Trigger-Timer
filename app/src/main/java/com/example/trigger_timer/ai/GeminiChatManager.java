package com.example.trigger_timer.ai;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.example.trigger_timer.manager.ApiKeyManager;
import com.example.trigger_timer.manager.GeminiKeyManager;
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
    private static final String KEY_NUTRITION_SCOPE = "nutrition_scope";
    private static final String KEY_SELECTED_NUTRITION_DATE = "selected_nutrition_date";

    public interface ChatListener {
        void onMessageAdded(ChatMessage message);
        void onMessageUpdated(ChatMessage message);
        void onLoadingStateChanged(boolean isLoading);
        void onHistoryReloaded();
        void onRetryStateChanged(String retryMessage);
        void onContextScopeChanged(ContextScope scope);
        default void onNutritionScopeChanged(NutritionScope scope, String targetDate) {}
    }

    private static GeminiChatManager instance;
    private final Context appContext;
    private final SharedPreferences chatPrefs;
    private final ApiKeyManager apiKeyManager;
    private final GeminiKeyManager keyManager;
    private final RecipeContextProvider contextProvider;
    private final RecipeManager recipeManager;
    private final MemoryManager memoryManager;
    private final ChatHistoryRepository historyRepository;
    private final GeminiClient geminiClient;
    private final ConversationCompressionManager compressionManager;
    private final ConversationContextManager contextManager;
    private final NutritionContextCompressor nutritionCompressor;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final List<ChatMessage> messageHistory = new ArrayList<>();
    private final List<ChatListener> listeners = new ArrayList<>();
    private boolean isLoading = false;
    private ContextScope contextScope = ContextScope.CURRENT_RECIPE;
    private String selectedRecipeId = null;

    private NutritionScope nutritionScope = NutritionScope.NONE;
    private String selectedNutritionDate = null;

    private GeminiChatManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.chatPrefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.keyManager = GeminiKeyManager.getInstance(appContext);
        this.apiKeyManager = ApiKeyManager.getInstance(appContext);
        this.contextProvider = new RecipeContextProvider(appContext);
        this.recipeManager = RecipeManager.getInstance(appContext);
        this.memoryManager = MemoryManager.getInstance(appContext);
        this.historyRepository = ChatHistoryRepository.getInstance(appContext);
        this.geminiClient = new GeminiClient(appContext);
        this.compressionManager = new ConversationCompressionManager(appContext, geminiClient, memoryManager);
        this.contextManager = ConversationContextManager.getInstance(appContext);
        this.nutritionCompressor = NutritionContextCompressor.getInstance(appContext);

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

        String savedNutrition = chatPrefs.getString(KEY_NUTRITION_SCOPE, NutritionScope.NONE.name());
        this.selectedNutritionDate = chatPrefs.getString(KEY_SELECTED_NUTRITION_DATE, null);
        try {
            this.nutritionScope = NutritionScope.valueOf(savedNutrition);
        } catch (Exception e) {
            this.nutritionScope = NutritionScope.NONE;
        }

        // Validate selected recipe existence
        if (contextScope == ContextScope.SELECTED_RECIPE) {
            if (selectedRecipeId == null || recipeManager.getRecipeById(selectedRecipeId) == null) {
                this.contextScope = ContextScope.NONE;
                this.selectedRecipeId = null;
            }
        }
    }

    public synchronized NutritionScope getNutritionScope() {
        return nutritionScope;
    }

    public synchronized void setNutritionScope(NutritionScope scope) {
        setNutritionScope(scope, null);
    }

    public synchronized void setNutritionScope(NutritionScope scope, String targetDate) {
        if (scope == null) return;
        this.nutritionScope = scope;
        this.selectedNutritionDate = targetDate;
        chatPrefs.edit()
                .putString(KEY_NUTRITION_SCOPE, scope.name())
                .putString(KEY_SELECTED_NUTRITION_DATE, targetDate)
                .apply();
        Log.d(TAG, "NutritionScope updated to: " + scope.name() + " (" + targetDate + ")");
        notifyNutritionScopeChanged(scope, targetDate != null ? targetDate : getEffectiveNutritionDate());
    }

    public synchronized String getSelectedNutritionDate() {
        return selectedNutritionDate;
    }

    public synchronized void setSelectedNutritionDate(String dateString) {
        this.selectedNutritionDate = dateString;
        this.nutritionScope = NutritionScope.SPECIFIC_DATE;
        chatPrefs.edit()
                .putString(KEY_NUTRITION_SCOPE, NutritionScope.SPECIFIC_DATE.name())
                .putString(KEY_SELECTED_NUTRITION_DATE, dateString)
                .apply();
        Log.d(TAG, "Selected nutrition date set to: " + dateString);
        notifyNutritionScopeChanged(NutritionScope.SPECIFIC_DATE, dateString);
    }

    public synchronized String getEffectiveNutritionDate() {
        if (nutritionScope == NutritionScope.TODAY) {
            return com.example.trigger_timer.model.MealRecord.formatDateString(System.currentTimeMillis());
        } else if (nutritionScope == NutritionScope.SPECIFIC_DATE) {
            return selectedNutritionDate != null ? selectedNutritionDate : com.example.trigger_timer.model.MealRecord.formatDateString(System.currentTimeMillis());
        }
        return null;
    }

    private void notifyNutritionScopeChanged(NutritionScope scope, String targetDate) {
        mainHandler.post(() -> {
            for (ChatListener l : listeners) {
                l.onNutritionScopeChanged(scope, targetDate);
            }
        });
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
        return keyManager.hasValidKey();
    }

    public ConversationCompressionManager getCompressionManager() {
        return compressionManager;
    }

    /**
     * Initializes default welcome message and persists it.
     */
    public synchronized void initWelcomeMessage() {
        if (!messageHistory.isEmpty()) return;

        ChatMessage welcome = new ChatMessage(
                ChatMessage.Sender.AI,
                "こんにちは！Trigger TimerのAIアシスタントです（Gemini 3.8 Flash連携）。\n\n" +
                        "筋トレ理論、フォーム、休養、栄養などの一般的な相談はもちろん、メニューの提案や既存レシピの確認・解説も行えます。\n\n" +
                        "上部の参照切り替えから「参照しない（一般会話）」「現在のレシピ」「レシピを選択」を切り替えることができます。\n" +
                        "「背中のトレーニングを作って。懸垂3セット2分休憩、ダンベルロウ3セット1分半」のように依頼すると、新しいトレーニングレシピを自動生成してアプリに追加することも可能です。"
        );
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
     * 3. Send Chat API (1 call, auto-rotates keys on 429)
     * 4. On success: persist AI response, check if deferred compression needed
     */
    public synchronized ChatMessage getRecentUnsavedProposedMeal() {
        int start = Math.max(0, messageHistory.size() - 10);
        for (int i = messageHistory.size() - 1; i >= start; i--) {
            ChatMessage msg = messageHistory.get(i);
            if (msg != null && msg.hasProposedMealRecord() && !msg.isMealSaved() && !msg.isMealDiscarded()) {
                return msg;
            }
        }
        return null;
    }

    /**
     * Sends a new user message to Gemini 3.8 Flash.
     *
     * Flow:
     * 1. Check if user is confirming a pending unsaved meal candidate ("追加して" etc.)
     * 2. Persist user message to complete history immediately (UI instant)
     * 3. Build AI context from ConversationContextManager (0ms, no API call)
     * 4. Route to recipe creation, natural language meal estimation, or normal chat
     * 5. On success: persist AI response, check if deferred compression needed
     */
    public synchronized void sendMessage(String userText) {
        if (userText == null || userText.trim().isEmpty() || isLoading) {
            return;
        }

        String cleanText = userText.trim();

        // 1. Check if user is confirming an unsaved proposed meal in recent history
        ChatMessage pendingMealMsg = getRecentUnsavedProposedMeal();
        if (pendingMealMsg != null && GeminiPromptBuilder.isMealConfirmationRequest(cleanText)) {
            // Add user message to history
            ChatMessage userMessage = new ChatMessage(ChatMessage.Sender.USER, cleanText);
            messageHistory.add(userMessage);
            historyRepository.saveHistory(messageHistory);
            notifyMessageAdded(userMessage);

            // Execute local database save directly
            com.example.trigger_timer.model.MealRecord meal = pendingMealMsg.getProposedMealRecord();
            saveProposedMeal(pendingMealMsg, meal, savedMeal -> {
                String confirmAiReply = "「" + savedMeal.getName() + "」を" + savedMeal.getDateString() + "の食事記録（カレンダー）に追加しました。";
                ChatMessage aiConfirmMsg = new ChatMessage(ChatMessage.Sender.AI, confirmAiReply);
                synchronized (GeminiChatManager.this) {
                    messageHistory.add(aiConfirmMsg);
                    historyRepository.saveHistory(messageHistory);
                }
                notifyMessageAdded(aiConfirmMsg);
            });
            return;
        }

        // 2. Capture snapshot of past conversation history BEFORE adding current user message
        List<ChatMessage> pastHistory = new ArrayList<>(messageHistory);

        // 3. Immediately persist User Message to Single Source of Truth and dispatch to UI (0ms)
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
     * Core API transmission:
     * - Context is built by ConversationContextManager (token-budgeted, no API call)
     * - Chat API is executed with multi-key rotation on 429
     * - Compression is deferred to background after successful chat response
     */
    private synchronized void executeApiTransmission(String cleanText, List<ChatMessage> pastHistory, boolean isRetry) {
        if (!keyManager.hasValidKey()) {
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

        // 2. Check intent: recipe creation vs meal log vs meal modification vs general chat
        boolean isRecipeRequest = GeminiPromptBuilder.isRecipeCreationRequest(cleanText);
        ChatMessage recentProposedMeal = getRecentUnsavedProposedMeal();
        boolean isMealMod = (recentProposedMeal != null && GeminiPromptBuilder.isMealModificationRequest(cleanText));
        boolean isMealLog = GeminiPromptBuilder.isMealLogRequest(cleanText) || isMealMod;

        // 3. Build nutrition context if scope is NOT NONE
        String nutritionContextText = null;
        if (this.nutritionScope != NutritionScope.NONE) {
            String targetDate = getEffectiveNutritionDate();
            if (targetDate != null) {
                nutritionContextText = nutritionCompressor.buildCompactNutritionContext(targetDate);
            }
        }

        // 4. Build system instruction
        String systemInstruction;
        if (isRecipeRequest) {
            systemInstruction = GeminiPromptBuilder.buildRecipeGenerationInstruction(activeScope, targetRecipe, memoryManager.getMemory());
        } else if (isMealLog) {
            String todayDate = com.example.trigger_timer.model.MealRecord.formatDateString(System.currentTimeMillis());
            String todayTime = com.example.trigger_timer.model.MealRecord.formatTimeString(System.currentTimeMillis());
            systemInstruction = GeminiPromptBuilder.buildNaturalLanguageMealPrompt(
                    cleanText,
                    isMealMod ? recentProposedMeal.getProposedMealRecord() : null,
                    todayDate,
                    todayTime
            );
        } else {
            systemInstruction = GeminiPromptBuilder.buildSystemInstruction(activeScope, targetRecipe, memoryManager.getMemory(), this.nutritionScope, nutritionContextText);
        }

        // 5. Log context metrics
        contextManager.logContextMetrics(
                pastHistory, systemInstruction, recentMessages, cleanText, false);

        // ─── Send Chat / Recipe / Meal API (with auto-rotation on 429) ───
        GeminiClient.GeminiCallback apiCallback = new GeminiClient.GeminiCallback() {
            @Override
            public void onSuccess(String responseText) {
                setLoading(false);
                notifyRetryState(null);

                // Parse response (plain text for normal chat, Structured JSON for recipe or meal creation)
                GeminiResponseParser.ParsedResponse parsed = GeminiResponseParser.parse(responseText);

                ChatMessage aiMessage;
                if (parsed.hasProposedMealRecord()) {
                    if (isMealMod && recentProposedMeal != null) {
                        recentProposedMeal.setMealDiscarded(true);
                        notifyMessageUpdated(recentProposedMeal);
                    }
                    aiMessage = new ChatMessage(
                            ChatMessage.Sender.AI,
                            parsed.getMessageText().isEmpty() ? "食事記録候補を生成しました。内容を確認し、カレンダーへ追加できます。" : parsed.getMessageText(),
                            parsed.getProposedMealRecord()
                    );
                } else if (parsed.hasProposedRecipe()) {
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
                triggerDeferredCompressionIfNeeded();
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

            @Override
            public void onKeyRotated(String oldKeyName, String newKeyName, int keyIndex, int totalKeys) {
                String rotMsg = "利用制限（429）を検知したため、「" + newKeyName + "」へ切り替えて再試行中... (" + (keyIndex + 1) + "/" + totalKeys + ")";
                notifyRetryState(rotMsg);
            }
        };

        if (isRecipeRequest) {
            geminiClient.generateRecipeContent(
                    systemInstruction,
                    recentMessages,
                    cleanText,
                    apiCallback
            );
        } else if (isMealLog) {
            geminiClient.generateMealAnalysisContent(
                    systemInstruction,
                    recentMessages,
                    cleanText,
                    apiCallback
            );
        } else {
            geminiClient.generateChatContent(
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
     */
    private void triggerDeferredCompressionIfNeeded() {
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

        String activeKey = keyManager.getActiveRawKey();
        compressionManager.executeCompression(
                activeKey,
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

    /**
     * Sends a food photo multimodal analysis message to Gemini 3.8 Flash.
     */
    public synchronized void sendPhotoMessage(byte[] imageBytes, String userPrompt) {
        if (imageBytes == null || imageBytes.length == 0 || isLoading) {
            return;
        }

        if (!keyManager.hasValidKey()) {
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

        String base64Image = android.util.Base64.encodeToString(imageBytes, android.util.Base64.NO_WRAP);
        String promptText = (userPrompt != null && !userPrompt.trim().isEmpty())
                ? userPrompt.trim()
                : "この食事の写真を解析して、内容と推定栄養素を教えてください。";

        ChatMessage userMessage = new ChatMessage(ChatMessage.Sender.USER, promptText, base64Image);
        messageHistory.add(userMessage);
        historyRepository.saveHistory(messageHistory);
        notifyMessageAdded(userMessage);

        setLoading(true);
        notifyRetryState("食事写真を解析中...");

        geminiClient.analyzeFoodPhoto(imageBytes, "image/jpeg", promptText, new GeminiClient.GeminiCallback() {
            @Override
            public void onSuccess(String responseText) {
                setLoading(false);
                notifyRetryState(null);

                GeminiResponseParser.ParsedResponse parsed = GeminiResponseParser.parse(responseText);
                ChatMessage aiMessage;
                if (parsed.hasProposedMealRecord()) {
                    aiMessage = new ChatMessage(
                            ChatMessage.Sender.AI,
                            parsed.getMessageText().isEmpty() ? "食事内容と栄養素を推定しました。内容を確認し、食事記録として保存できます。" : parsed.getMessageText(),
                            parsed.getProposedMealRecord()
                    );
                } else {
                    aiMessage = new ChatMessage(ChatMessage.Sender.AI, parsed.getMessageText());
                }

                synchronized (GeminiChatManager.this) {
                    messageHistory.add(aiMessage);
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
                notifyRetryState("Geminiへの接続が一時的に混雑しています。再接続中... (試行 " + attempt + "/" + maxRetries + ")");
            }

            @Override
            public void onKeyRotated(String oldKeyName, String newKeyName, int keyIndex, int totalKeys) {
                notifyRetryState("利用制限（429）を検知したため、「" + newKeyName + "」へ切り替えて画像解析を再試行中...");
            }
        });
    }

    public interface OnMealSavedCallback {
        void onMealSaved(com.example.trigger_timer.model.MealRecord meal);
    }

    /**
     * Saves an AI-proposed MealRecord into persistent SQLite repository.
     */
    public synchronized void saveProposedMeal(ChatMessage message, com.example.trigger_timer.model.MealRecord meal) {
        saveProposedMeal(message, meal, null);
    }

    public synchronized void saveProposedMeal(ChatMessage message, com.example.trigger_timer.model.MealRecord meal, OnMealSavedCallback callback) {
        if (message == null || meal == null) return;

        if (meal.getDateString() == null || meal.getDateString().isEmpty()) {
            meal.setDateString(com.example.trigger_timer.model.MealRecord.formatDateString(System.currentTimeMillis()));
        }

        com.example.trigger_timer.manager.MealRepository.getInstance(appContext).saveMealRecord(meal, new com.example.trigger_timer.manager.MealRepository.OperationCallback() {
            @Override
            public void onSuccess() {
                message.setMealSaved(true);
                notifyMessageUpdated(message);
                historyRepository.saveHistory(messageHistory);
                nutritionCompressor.invalidateCacheForDate(meal.getDateString());
                addSystemNotification("「" + meal.getName() + "」を" + meal.getDateString() + "の食事記録に保存しました。");
                if (callback != null) {
                    mainHandler.post(() -> callback.onMealSaved(meal));
                }
            }

            @Override
            public void onError(Exception e) {
                Log.e(TAG, "Failed to save proposed meal", e);
                addSystemNotification("食事記録の保存に失敗しました: " + e.getMessage());
            }
        });
    }

    /**
     * Discards an AI-proposed MealRecord card.
     */
    public synchronized void discardProposedMeal(ChatMessage message) {
        if (message == null) return;
        message.setMealDiscarded(true);
        notifyMessageUpdated(message);
        historyRepository.saveHistory(messageHistory);
    }

    private void notifyHistoryReload() {
        mainHandler.post(() -> {
            for (ChatListener l : listeners) {
                l.onHistoryReloaded();
            }
        });
    }
}
