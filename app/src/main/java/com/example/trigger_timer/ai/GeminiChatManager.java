package com.example.trigger_timer.ai;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.example.trigger_timer.manager.ApiKeyManager;
import com.example.trigger_timer.manager.GeminiKeyManager;
import com.example.trigger_timer.manager.GeminiModelManager;
import com.example.trigger_timer.manager.RecipeManager;
import com.example.trigger_timer.model.TrainingRecipe;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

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
    private static final String KEY_SELECTED_MODEL = "selected_gemini_model";

    public interface ChatListener {
        void onMessageAdded(ChatMessage message);
        void onMessageUpdated(ChatMessage message);
        void onLoadingStateChanged(boolean isLoading);
        void onHistoryReloaded();
        void onRetryStateChanged(String retryMessage);
        void onContextScopeChanged(ContextScope scope);
        default void onNutritionScopeChanged(NutritionScope scope, String targetDate) {}
        default void onChatActionModeChanged(ChatActionMode mode) {}
        default void onModelChanged(String model) {}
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
    private Handler mainHandler;
    private Executor chatExecutor;

    private final List<ChatMessage> messageHistory = new ArrayList<>();
    private final List<ChatListener> listeners = new ArrayList<>();
    private boolean isLoading = false;
    private ContextScope contextScope = ContextScope.CURRENT_RECIPE;
    private String selectedRecipeId = null;

    private NutritionScope nutritionScope = NutritionScope.NONE;
    private String selectedNutritionDate = null;

    private ChatActionMode chatActionMode = ChatActionMode.OFF;
    private String selectedModel = GeminiModelManager.MODEL_LITE;

    // Explicit state manager for pending AI proposals (Recipes and Meals)
    private PendingCandidate activeCandidate = null;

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
        this.chatExecutor = (geminiClient != null && geminiClient.getChatExecutor() != null)
                ? geminiClient.getChatExecutor()
                : Executors.newFixedThreadPool(2);
        try {
            this.mainHandler = new Handler(Looper.getMainLooper());
        } catch (Throwable t) {
            this.mainHandler = null;
        }

        loadSavedScope();
        loadPersistentHistory();
    }

    // Visible for testing
    public GeminiChatManager(Context context,
                             SharedPreferences prefs,
                             GeminiKeyManager keyManager,
                             ApiKeyManager apiKeyManager,
                             RecipeContextProvider contextProvider,
                             RecipeManager recipeManager,
                             MemoryManager memoryManager,
                             ChatHistoryRepository historyRepository,
                             GeminiClient geminiClient,
                             ConversationCompressionManager compressionManager,
                             ConversationContextManager contextManager,
                             NutritionContextCompressor nutritionCompressor) {
        this.appContext = context != null ? context.getApplicationContext() : null;
        this.chatPrefs = prefs;
        this.keyManager = keyManager;
        this.apiKeyManager = apiKeyManager;
        this.contextProvider = contextProvider;
        this.recipeManager = recipeManager;
        this.memoryManager = memoryManager;
        this.historyRepository = historyRepository;
        this.geminiClient = geminiClient;
        this.compressionManager = compressionManager;
        this.contextManager = contextManager;
        this.nutritionCompressor = nutritionCompressor;
        if (context != null) {
            this.chatExecutor = (geminiClient != null && geminiClient.getChatExecutor() != null)
                    ? geminiClient.getChatExecutor()
                    : Executors.newFixedThreadPool(2);
        } else {
            this.chatExecutor = Runnable::run;
        }
        try {
            this.mainHandler = new Handler(Looper.getMainLooper());
        } catch (Throwable t) {
            this.mainHandler = null;
        }

        if (chatPrefs != null) {
            loadSavedScope();
        }
        if (historyRepository != null) {
            loadPersistentHistory();
        }
    }

    public void setMainHandler(Handler handler) {
        this.mainHandler = handler;
    }

    public void setChatExecutor(Executor chatExecutor) {
        this.chatExecutor = chatExecutor;
    }

    public Executor getChatExecutor() {
        return chatExecutor;
    }

    private void postToMain(Runnable r) {
        if (mainHandler == null || !mainHandler.post(r)) {
            r.run();
        }
    }

    public static synchronized GeminiChatManager getInstance(Context context) {
        if (instance == null) {
            instance = new GeminiChatManager(context);
        }
        return instance;
    }

    private void loadSavedScope() {
        if (chatPrefs == null) return;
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
            if (selectedRecipeId == null || (recipeManager != null && recipeManager.getRecipeById(selectedRecipeId) == null)) {
                this.contextScope = ContextScope.NONE;
                this.selectedRecipeId = null;
            }
        }

        String savedModel = chatPrefs.getString(KEY_SELECTED_MODEL, GeminiModelManager.MODEL_LITE);
        this.selectedModel = GeminiModelManager.MODEL_ADVANCED.equals(savedModel)
                ? GeminiModelManager.MODEL_ADVANCED
                : GeminiModelManager.MODEL_LITE;
        syncSelectedModelToManager(this.selectedModel);
    }

    private void syncSelectedModelToManager(String model) {
        GeminiModelManager.getInstance().setSelectedModel(model);
        if (geminiClient != null && geminiClient.getModelManager() != null) {
            geminiClient.getModelManager().setSelectedModel(model);
        }
    }

    public synchronized String getSelectedModel() {
        return selectedModel;
    }

    public synchronized void setSelectedModel(String model) {
        String normalized = GeminiModelManager.MODEL_ADVANCED.equals(model)
                ? GeminiModelManager.MODEL_ADVANCED
                : GeminiModelManager.MODEL_LITE;
        this.selectedModel = normalized;
        syncSelectedModelToManager(normalized);
        if (chatPrefs != null) {
            chatPrefs.edit().putString(KEY_SELECTED_MODEL, normalized).apply();
        }
        Log.d(TAG, "Selected Gemini model updated to: " + normalized);
        notifyModelChanged(normalized);
    }

    private void notifyModelChanged(String model) {
        postToMain(() -> {
            for (ChatListener l : listeners) {
                l.onModelChanged(model);
            }
        });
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
        if (chatPrefs != null) {
            chatPrefs.edit()
                    .putString(KEY_NUTRITION_SCOPE, scope.name())
                    .putString(KEY_SELECTED_NUTRITION_DATE, targetDate)
                    .apply();
        }
        Log.d(TAG, "NutritionScope updated to: " + scope.name() + " (" + targetDate + ")");
        notifyNutritionScopeChanged(scope, targetDate != null ? targetDate : getEffectiveNutritionDate());
    }

    public synchronized String getSelectedNutritionDate() {
        return selectedNutritionDate;
    }

    public synchronized void setSelectedNutritionDate(String dateString) {
        this.selectedNutritionDate = dateString;
        this.nutritionScope = NutritionScope.SPECIFIC_DATE;
        if (chatPrefs != null) {
            chatPrefs.edit()
                    .putString(KEY_NUTRITION_SCOPE, NutritionScope.SPECIFIC_DATE.name())
                    .putString(KEY_SELECTED_NUTRITION_DATE, dateString)
                    .apply();
        }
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
        postToMain(() -> {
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
        if (chatPrefs != null) {
            chatPrefs.edit().putString(KEY_CONTEXT_SCOPE, scope.name()).apply();
        }
        Log.d(TAG, "ContextScope updated to: " + scope.name());
        notifyScopeChanged(scope);
    }

    public synchronized ChatActionMode getChatActionMode() {
        return chatActionMode;
    }

    public synchronized void setChatActionMode(ChatActionMode mode) {
        this.chatActionMode = (mode != null) ? mode : ChatActionMode.OFF;
        Log.d(TAG, "ChatActionMode updated to: " + this.chatActionMode.name());
        notifyChatActionModeChanged(this.chatActionMode);
    }

    private void notifyChatActionModeChanged(ChatActionMode mode) {
        postToMain(() -> {
            for (ChatListener l : listeners) {
                l.onChatActionModeChanged(mode);
            }
        });
    }

    public synchronized String getSelectedRecipeId() {
        return selectedRecipeId;
    }

    public synchronized TrainingRecipe getSelectedRecipe() {
        if (selectedRecipeId != null && recipeManager != null) {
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
        if (chatPrefs != null) {
            chatPrefs.edit()
                    .putString(KEY_CONTEXT_SCOPE, ContextScope.SELECTED_RECIPE.name())
                    .putString(KEY_SELECTED_RECIPE_ID, recipeId)
                    .apply();
        }
        Log.d(TAG, "Selected recipe set to id=" + recipeId);
        notifyScopeChanged(ContextScope.SELECTED_RECIPE);
    }

    private void notifyScopeChanged(ContextScope scope) {
        postToMain(() -> {
            for (ChatListener l : listeners) {
                l.onContextScopeChanged(scope);
            }
        });
    }

    private synchronized void loadPersistentHistory() {
        messageHistory.clear();
        if (historyRepository != null) {
            List<ChatMessage> saved = historyRepository.loadHistory();
            if (saved != null && !saved.isEmpty()) {
                messageHistory.addAll(saved);
                Log.d(TAG, "Restored " + messageHistory.size() + " messages from ChatHistoryRepository.");
                restoreActiveCandidateFromHistory();
            } else {
                initWelcomeMessage();
            }
        } else {
            initWelcomeMessage();
        }
    }

    private void restoreActiveCandidateFromHistory() {
        int start = Math.max(0, messageHistory.size() - 10);
        for (int i = messageHistory.size() - 1; i >= start; i--) {
            ChatMessage msg = messageHistory.get(i);
            if (msg == null) continue;

            if (msg.hasProposedRecipe() && !msg.isRecipeAdded()) {
                PendingCandidate.State st = msg.isRecipeCancelled() ? PendingCandidate.State.HIDDEN : PendingCandidate.State.DRAFT;
                PendingCandidate cand = new PendingCandidate(
                        msg.getCandidateId() != null ? msg.getCandidateId() : UUID.randomUUID().toString(),
                        msg.getId(),
                        PendingCandidate.Type.RECIPE,
                        st,
                        msg.getProposedRecipe(),
                        null,
                        msg.getTimestamp(),
                        msg.getTimestamp(),
                        messageHistory.size() - 1 - i
                );
                if (!cand.isExpired()) {
                    this.activeCandidate = cand;
                    Log.d(TAG, "Restored active recipe candidate (state=" + st.name() + ").");
                    return;
                }
            } else if (msg.hasProposedMealRecord() && !msg.isMealSaved()) {
                PendingCandidate.State st = msg.isMealDiscarded() ? PendingCandidate.State.HIDDEN : PendingCandidate.State.DRAFT;
                PendingCandidate cand = new PendingCandidate(
                        msg.getCandidateId() != null ? msg.getCandidateId() : UUID.randomUUID().toString(),
                        msg.getId(),
                        PendingCandidate.Type.MEAL,
                        st,
                        null,
                        msg.getProposedMealRecord(),
                        msg.getTimestamp(),
                        msg.getTimestamp(),
                        messageHistory.size() - 1 - i
                );
                if (!cand.isExpired()) {
                    this.activeCandidate = cand;
                    Log.d(TAG, "Restored active meal candidate (state=" + st.name() + ").");
                    return;
                }
            }
        }
    }

    public synchronized PendingCandidate getActiveCandidate() {
        return activeCandidate;
    }

    public synchronized void setActiveCandidate(PendingCandidate candidate) {
        this.activeCandidate = candidate;
    }

    private ChatMessage findMessageById(String messageId) {
        if (messageId == null) return null;
        for (ChatMessage msg : messageHistory) {
            if (msg != null && messageId.equals(msg.getId())) {
                return msg;
            }
        }
        return null;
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

    public synchronized void addMessageForTesting(ChatMessage msg) {
        if (msg != null) {
            messageHistory.add(msg);
        }
    }

    public synchronized void clearHistoryForTesting() {
        messageHistory.clear();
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
                "こんにちは！Trigger TimerのAIアシスタントです（Gemini AI連携）。\n\n" +
                        "筋トレ理論、フォーム、休養、栄養などの一般的な相談はもちろん、トレーニングメニューの作成や食事記録・栄養解析も行えます。\n\n" +
                        "・上部のモデル切替から「3.5 Lite（高速）」と「4 Hydrogen（高精度）」を切り替えられます。\n" +
                        "・モード切替を「食事」または「トレーニングメニュー」にすると、登録用カードを自動生成できます。\n" +
                        "・参照設定から「レシピ」「食事記録」の参照対象を選択できます。"
        );
        messageHistory.add(welcome);
        if (historyRepository != null) {
            historyRepository.saveHistory(messageHistory);
        }
        notifyMessageAdded(welcome);
    }

    /**
     * Returns the most recent unsaved AI-proposed meal message for modification handling.
     */
    public synchronized ChatMessage getRecentUnsavedProposedMeal() {
        if (activeCandidate != null && activeCandidate.getType() == PendingCandidate.Type.MEAL && activeCandidate.isModifiable()) {
            ChatMessage msg = findMessageById(activeCandidate.getMessageId());
            if (msg != null && !msg.isMealSaved()) {
                return msg;
            }
        }
        int start = Math.max(0, messageHistory.size() - 10);
        for (int i = messageHistory.size() - 1; i >= start; i--) {
            ChatMessage msg = messageHistory.get(i);
            if (msg != null && msg.hasProposedMealRecord() && !msg.isMealSaved()) {
                return msg;
            }
        }
        return null;
    }

    /**
     * Sends a new user message to Gemini AI (gemini-3.5-flash-lite / gemini-4-hydrogen).
     *
     * Flow:
     * 1. Check expiration of active candidate
     * 2. Check explicit discard ("もう記録しない", "完全に破棄して", "忘れて" etc.)
     * 3. Check confirmation ("追加して", "登録して", "カレンダーに追加" etc.)
     * 4. Check candidate modification request (sets/exercises/portions/mealType etc.)
     * 5. Check ambiguous modification request without candidate (clarify rather than hallucinate)
     * 6. Execute API transmission (recipe creation, meal analysis, or general chat)
     */
    public synchronized void sendMessage(String userText) {
        if (userText == null || userText.trim().isEmpty() || isLoading) {
            return;
        }

        String cleanText = userText.trim();

        // 0. Check expiration of active candidate
        if (activeCandidate != null && activeCandidate.isExpired()) {
            activeCandidate.markDiscarded();
            activeCandidate = null;
        }

        // 1. Check if user explicitly requests discarding the pending candidate ("もう記録しない", "完全に破棄して", "忘れて", etc.)
        if (activeCandidate != null && activeCandidate.isModifiable() && GeminiPromptBuilder.isExplicitDiscardRequest(cleanText)) {
            activeCandidate.markDiscarded();
            ChatMessage oldMsg = findMessageById(activeCandidate.getMessageId());
            if (oldMsg != null) {
                oldMsg.setCandidateState(PendingCandidate.State.DISCARDED);
                notifyMessageUpdated(oldMsg);
            }
            activeCandidate = null;

            ChatMessage userMessage = new ChatMessage(ChatMessage.Sender.USER, cleanText);
            messageHistory.add(userMessage);

            ChatMessage aiReply = new ChatMessage(ChatMessage.Sender.AI, "承知いたしました。先ほどの登録候補は破棄しました。他にお手伝いできることはありますか？");
            messageHistory.add(aiReply);
            if (historyRepository != null) {
                historyRepository.saveHistory(messageHistory);
            }
            notifyMessageAdded(userMessage);
            notifyMessageAdded(aiReply);
            return;
        }

        // 2. Check if user is confirming an unsaved pending candidate ("追加して", "これで登録", "カレンダーに追加" etc.)
        if (activeCandidate != null && activeCandidate.isModifiable() && GeminiPromptBuilder.isConfirmationRequest(cleanText)) {
            ChatMessage userMessage = new ChatMessage(ChatMessage.Sender.USER, cleanText);
            messageHistory.add(userMessage);
            if (historyRepository != null) {
                historyRepository.saveHistory(messageHistory);
            }
            notifyMessageAdded(userMessage);

            if (activeCandidate.getType() == PendingCandidate.Type.MEAL) {
                com.example.trigger_timer.model.MealRecord meal = activeCandidate.getMeal();
                ChatMessage targetMsg = findMessageById(activeCandidate.getMessageId());
                saveProposedMeal(targetMsg, meal, savedMeal -> {
                    String confirmAiReply = "「" + savedMeal.getName() + "」を" + savedMeal.getDateString() + "の食事記録（カレンダー）に追加しました。";
                    ChatMessage aiConfirmMsg = new ChatMessage(ChatMessage.Sender.AI, confirmAiReply);
                    synchronized (GeminiChatManager.this) {
                        messageHistory.add(aiConfirmMsg);
                        if (historyRepository != null) {
                            historyRepository.saveHistory(messageHistory);
                        }
                    }
                    notifyMessageAdded(aiConfirmMsg);
                });
                return;
            } else if (activeCandidate.getType() == PendingCandidate.Type.RECIPE) {
                TrainingRecipe recipe = activeCandidate.getRecipe();
                ChatMessage targetMsg = findMessageById(activeCandidate.getMessageId());
                confirmProposedRecipe(targetMsg, recipe);
                String confirmAiReply = "「" + recipe.getName() + "」をトレーニングレシピに追加しました。";
                ChatMessage aiConfirmMsg = new ChatMessage(ChatMessage.Sender.AI, confirmAiReply);
                messageHistory.add(aiConfirmMsg);
                if (historyRepository != null) {
                    historyRepository.saveHistory(messageHistory);
                }
                notifyMessageAdded(aiConfirmMsg);
                return;
            }
        }

        // 3. Check if user is modifying a pending candidate
        boolean isCandidateMod = (activeCandidate != null && activeCandidate.isModifiable()
                && GeminiPromptBuilder.isPendingCandidateModificationRequest(cleanText, activeCandidate));

        // 4. Check if user issued an ambiguous modification request when NO candidate is active (mode-gated)
        ChatActionMode sendMode;
        synchronized (this) {
            sendMode = this.chatActionMode;
        }

        boolean shouldClarifyModification = false;
        String clarifyText = null;

        if (!isCandidateMod && (activeCandidate == null || !activeCandidate.isModifiable())) {
            if (sendMode == ChatActionMode.TRAINING_MENU
                    && GeminiPromptBuilder.isRecipeModificationRequest(cleanText)
                    && !GeminiPromptBuilder.isRecipeCreationRequest(cleanText)
                    && contextScope == ContextScope.NONE) {
                shouldClarifyModification = true;
                clarifyText = "どのトレーニング種目やメニューの修正でしょうか？ご希望の種目名やメニューを教えていただければ、新しくレシピを作成します。";
            } else if (sendMode == ChatActionMode.MEAL
                    && GeminiPromptBuilder.isMealModificationRequest(cleanText)
                    && !GeminiPromptBuilder.isMealLogRequest(cleanText)
                    && getRecentUnsavedProposedMeal() == null) {
                shouldClarifyModification = true;
                clarifyText = "どの食事記録の修正でしょうか？食品名や食べた分量を教えていただければ、新しく食事記録の候補を作成します。";
            }
        }

        if (shouldClarifyModification && clarifyText != null) {
            ChatMessage userMessage = new ChatMessage(ChatMessage.Sender.USER, cleanText);
            messageHistory.add(userMessage);
            ChatMessage aiReply = new ChatMessage(ChatMessage.Sender.AI, clarifyText);
            messageHistory.add(aiReply);
            if (historyRepository != null) {
                historyRepository.saveHistory(messageHistory);
            }
            notifyMessageAdded(userMessage);
            notifyMessageAdded(aiReply);
            return;
        }

        // 5. Normal processing turn count increment
        if (activeCandidate != null && !isCandidateMod) {
            activeCandidate.incrementTurnCount();
        }

        List<ChatMessage> pastHistory = new ArrayList<>(messageHistory);

        ChatMessage userMessage = new ChatMessage(ChatMessage.Sender.USER, cleanText);
        messageHistory.add(userMessage);
        if (historyRepository != null) {
            historyRepository.saveHistory(messageHistory);
        }
        notifyMessageAdded(userMessage);

        executeApiTransmission(cleanText, pastHistory, false, isCandidateMod ? activeCandidate : null);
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
                if (historyRepository != null) {
                    historyRepository.saveHistory(messageHistory);
                }
                notifyHistoryReload();
            }
        }

        List<ChatMessage> pastHistory = new ArrayList<>(messageHistory);
        executeApiTransmission(cleanText, pastHistory, true, null);
    }

    private void executeApiTransmission(String cleanText, List<ChatMessage> pastHistory, boolean isRetry, PendingCandidate pendingRevisionCandidate) {
        if (keyManager == null || !keyManager.hasValidKey()) {
            ChatMessage errMessage = new ChatMessage(
                    ChatMessage.Sender.SYSTEM,
                    "Gemini APIキーが設定されていません。右上の設定アイコンからAPIキーを登録してください。",
                    true
            );
            synchronized (this) {
                messageHistory.add(errMessage);
                if (historyRepository != null) {
                    historyRepository.saveHistory(messageHistory);
                }
            }
            notifyMessageAdded(errMessage);
            return;
        }

        setLoading(true);
        notifyRetryState(null);

        Executor exec = (chatExecutor != null) ? chatExecutor : Runnable::run;
        exec.execute(() -> {
            try {
                // ─── Determine target recipe based on mode ───
                ContextScope activeScope;
                TrainingRecipe targetRecipe = null;
                synchronized (GeminiChatManager.this) {
                    activeScope = GeminiChatManager.this.contextScope;
                }

                if (activeScope == ContextScope.CURRENT_RECIPE) {
                    targetRecipe = (contextProvider != null) ? contextProvider.getCurrentRecipe() : null;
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

                // ─── Build AI Context (Single Source of Truth) ───

                // 1. Resolve nutrition scope and context
                String nutritionContextText = null;
                NutritionScope activeNutritionScope;
                synchronized (GeminiChatManager.this) {
                    activeNutritionScope = GeminiChatManager.this.nutritionScope;
                }
                if (activeNutritionScope != NutritionScope.NONE && nutritionCompressor != null) {
                    String targetDate = getEffectiveNutritionDate();
                    if (targetDate != null) {
                        nutritionContextText = nutritionCompressor.buildCompactNutritionContext(targetDate);
                    }
                }

                ChatActionMode activeActionMode;
                synchronized (GeminiChatManager.this) {
                    activeActionMode = GeminiChatManager.this.chatActionMode;
                }

                // 2. Check intent: revision vs recipe creation vs meal log vs general chat
                boolean isRecipeRequest = false;
                boolean isMealLog = false;
                String systemInstruction;

                com.example.trigger_timer.ai.model.ConversationMemory memory = (memoryManager != null) ? memoryManager.getMemory() : null;

                if (pendingRevisionCandidate != null) {
                    pendingRevisionCandidate.markEditing();
                    if (pendingRevisionCandidate.getType() == PendingCandidate.Type.RECIPE) {
                        isRecipeRequest = true;
                        systemInstruction = GeminiPromptBuilder.buildRecipeRevisionInstruction(
                                pendingRevisionCandidate.getRecipe(), cleanText, memory);
                    } else {
                        isMealLog = true;
                        String todayDate = com.example.trigger_timer.model.MealRecord.formatDateString(System.currentTimeMillis());
                        String todayTime = com.example.trigger_timer.model.MealRecord.formatTimeString(System.currentTimeMillis());
                        systemInstruction = GeminiPromptBuilder.buildNaturalLanguageMealPrompt(
                                cleanText,
                                pendingRevisionCandidate.getMeal(),
                                todayDate,
                                todayTime
                        );
                    }
                } else {
                    if (activeActionMode == ChatActionMode.MEAL) {
                        isRecipeRequest = false;
                        isMealLog = true;
                        ChatMessage recentProposedMeal = getRecentUnsavedProposedMeal();
                        boolean isMealMod = (recentProposedMeal != null && GeminiPromptBuilder.isMealModificationRequest(cleanText));

                        String todayDate = com.example.trigger_timer.model.MealRecord.formatDateString(System.currentTimeMillis());
                        String todayTime = com.example.trigger_timer.model.MealRecord.formatTimeString(System.currentTimeMillis());
                        systemInstruction = GeminiPromptBuilder.buildNaturalLanguageMealPrompt(
                                cleanText,
                                isMealMod && recentProposedMeal != null ? recentProposedMeal.getProposedMealRecord() : null,
                                todayDate,
                                todayTime
                        );
                    } else if (activeActionMode == ChatActionMode.TRAINING_MENU) {
                        isMealLog = false;
                        isRecipeRequest = true;

                        systemInstruction = GeminiPromptBuilder.buildRecipeGenerationInstruction(activeScope, targetRecipe, memory);
                    } else {
                        // OFF Mode: Normal conversation only, no proactive candidate generation
                        isRecipeRequest = false;
                        isMealLog = false;
                        systemInstruction = GeminiPromptBuilder.buildSystemInstruction(ChatActionMode.OFF, activeScope, targetRecipe, memory, activeNutritionScope, nutritionContextText);
                    }
                }

                // 3. Assemble and budget finalized context (Single Source of Truth)
                ConversationContextManager effectiveContextManager = (contextManager != null)
                        ? contextManager
                        : new ConversationContextManager();

                FinalizedAiContext finalizedContext = effectiveContextManager.buildFinalizedContext(
                        systemInstruction,
                        pastHistory,
                        cleanText,
                        activeScope,
                        targetRecipe,
                        activeNutritionScope,
                        nutritionContextText,
                        memory,
                        activeActionMode
                );

                effectiveContextManager.logContextMetrics(pastHistory, finalizedContext, false);

                // ─── Send Chat / Recipe / Meal API (with auto-rotation on 429) ───
                GeminiClient.GeminiCallback apiCallback = new GeminiClient.GeminiCallback() {
                    @Override
                    public void onSuccess(String responseText) {
                        setLoading(false);
                        notifyRetryState(null);

                        try {
                            // Parse response (plain text for normal chat, Structured JSON for recipe or meal creation)
                            GeminiResponseParser.ParsedResponse parsed = GeminiResponseParser.parse(responseText);

                            ChatMessage aiMessage;
                            boolean allowMealCandidate = (activeActionMode == ChatActionMode.MEAL)
                                    || (pendingRevisionCandidate != null && pendingRevisionCandidate.getType() == PendingCandidate.Type.MEAL);
                            boolean allowRecipeCandidate = (activeActionMode == ChatActionMode.TRAINING_MENU)
                                    || (pendingRevisionCandidate != null && pendingRevisionCandidate.getType() == PendingCandidate.Type.RECIPE);

                            if (parsed.hasProposedMealRecord() && allowMealCandidate) {
                                if (pendingRevisionCandidate != null) {
                                    pendingRevisionCandidate.markDiscarded();
                                    ChatMessage oldMsg = findMessageById(pendingRevisionCandidate.getMessageId());
                                    if (oldMsg != null) {
                                        oldMsg.setMealDiscarded(true);
                                        oldMsg.setCandidateState(PendingCandidate.State.DISCARDED);
                                        notifyMessageUpdated(oldMsg);
                                    }
                                } else if (activeCandidate != null && activeCandidate.getType() == PendingCandidate.Type.MEAL) {
                                    activeCandidate.markDiscarded();
                                }
                                aiMessage = new ChatMessage(
                                        ChatMessage.Sender.AI,
                                        parsed.getMessageText().isEmpty() ? "食事記録候補を生成しました。内容を確認し、カレンダーへ追加できます。" : parsed.getMessageText(),
                                        parsed.getProposedMealRecord()
                                );
                                PendingCandidate newCandidate = new PendingCandidate(aiMessage.getId(), parsed.getProposedMealRecord());
                                activeCandidate = newCandidate;
                                aiMessage.setCandidateId(newCandidate.getId());
                                aiMessage.setCandidateState(PendingCandidate.State.DRAFT);
                            } else if (parsed.hasProposedRecipe() && allowRecipeCandidate) {
                                if (pendingRevisionCandidate != null) {
                                    pendingRevisionCandidate.markDiscarded();
                                    ChatMessage oldMsg = findMessageById(pendingRevisionCandidate.getMessageId());
                                    if (oldMsg != null) {
                                        oldMsg.setRecipeCancelled(true);
                                        oldMsg.setCandidateState(PendingCandidate.State.DISCARDED);
                                        notifyMessageUpdated(oldMsg);
                                    }
                                } else if (activeCandidate != null && activeCandidate.getType() == PendingCandidate.Type.RECIPE) {
                                    activeCandidate.markDiscarded();
                                }
                                aiMessage = new ChatMessage(
                                        ChatMessage.Sender.AI,
                                        parsed.getMessageText().isEmpty() ? "新しいトレーニングレシピを生成しました。" : parsed.getMessageText(),
                                        parsed.getProposedRecipe()
                                );
                                PendingCandidate newCandidate = new PendingCandidate(aiMessage.getId(), parsed.getProposedRecipe());
                                activeCandidate = newCandidate;
                                aiMessage.setCandidateId(newCandidate.getId());
                                aiMessage.setCandidateState(PendingCandidate.State.DRAFT);
                            } else {
                                boolean expectsStructuredCard = allowMealCandidate || allowRecipeCandidate;
                                String msgText = parsed.getMessageText() != null ? parsed.getMessageText().trim() : "";
                                if (expectsStructuredCard && (parsed.getValidationError() != null
                                        || GeminiResponseParser.looksLikeRawJson(msgText)
                                        || msgText.isEmpty())) {
                                    String errText = allowRecipeCandidate
                                            ? "トレーニングメニューのカード生成に失敗しました。もう一度送信してください。"
                                            : "食事記録カードの生成に失敗しました。もう一度送信してください。";
                                    ChatMessage errMsg = new ChatMessage(ChatMessage.Sender.SYSTEM, errText, true);
                                    errMsg.setRetryable(true);
                                    errMsg.setRetryUserText(cleanText);
                                    aiMessage = errMsg;
                                } else {
                                    aiMessage = new ChatMessage(ChatMessage.Sender.AI, msgText);
                                }
                            }

                            synchronized (GeminiChatManager.this) {
                                messageHistory.add(aiMessage);
                                // Immediately persist AI response to complete history
                                if (historyRepository != null) {
                                    historyRepository.saveHistory(messageHistory);
                                }
                            }
                            notifyMessageAdded(aiMessage);

                            // ─── Deferred Compression Check ───
                            triggerDeferredCompressionIfNeeded();
                        } catch (Throwable t) {
                            Log.e(TAG, "Error handling Gemini success response", t);
                            ChatMessage errMessage = new ChatMessage(ChatMessage.Sender.SYSTEM, "応答の解析中にエラーが発生しました: " + t.getMessage(), true);
                            synchronized (GeminiChatManager.this) {
                                messageHistory.add(errMessage);
                                if (historyRepository != null) {
                                    historyRepository.saveHistory(messageHistory);
                                }
                            }
                            notifyMessageAdded(errMessage);
                        }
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
                            if (historyRepository != null) {
                                historyRepository.saveHistory(messageHistory);
                            }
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

                    @Override
                    public void onModelFallback(String fromModel, String toModel, String reason) {
                        String fbMsg = GeminiModelManager.getDisplayName(fromModel) + " が混雑・制限中のため "
                                + GeminiModelManager.getDisplayName(toModel) + " へ切り替え中...";
                        notifyRetryState(fbMsg);
                    }
                };

                if (isRecipeRequest) {
                    geminiClient.generateRecipeContent(
                            finalizedContext,
                            apiCallback
                    );
                } else if (isMealLog) {
                    geminiClient.generateMealAnalysisContent(
                            finalizedContext,
                            apiCallback
                    );
                } else {
                    geminiClient.generateChatContent(
                            finalizedContext,
                            apiCallback
                    );
                }
            } catch (Throwable t) {
                Log.e(TAG, "Unexpected error in executeApiTransmission", t);
                setLoading(false);
                notifyRetryState(null);
                ChatMessage errMessage = new ChatMessage(ChatMessage.Sender.SYSTEM, "リクエスト処理中にエラーが発生しました: " + t.getMessage(), true);
                errMessage.setRetryable(true);
                errMessage.setRetryUserText(cleanText);
                synchronized (GeminiChatManager.this) {
                    messageHistory.add(errMessage);
                    if (historyRepository != null) {
                        historyRepository.saveHistory(messageHistory);
                    }
                }
                notifyMessageAdded(errMessage);
            }
        });
    }

    /**
     * Triggers deferred compression in background if needed.
     * Runs AFTER a successful chat response, not during it.
     */
    private void triggerDeferredCompressionIfNeeded() {
        Executor compExecutor = (geminiClient != null && geminiClient.getCompressionExecutor() != null)
                ? geminiClient.getCompressionExecutor()
                : Runnable::run;

        compExecutor.execute(() -> {
            try {
                if (contextManager == null || compressionManager == null || keyManager == null) {
                    return;
                }

                List<ChatMessage> currentHistory;
                synchronized (GeminiChatManager.this) {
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
                                contextManager.onCompressionFailed();
                                Log.w(TAG, "Deferred compression failed (non-critical): " + errorMessage);
                                // Compression failure is non-fatal; next chat will retry if needed
                            }
                        }
                );
            } catch (Throwable t) {
                Log.w(TAG, "Unexpected error in triggerDeferredCompressionIfNeeded", t);
                if (contextManager != null) {
                    contextManager.setCompressionPending(false);
                    contextManager.onCompressionFailed();
                }
            }
        });
    }

    public synchronized void addSystemNotification(String text) {
        ChatMessage sysMsg = new ChatMessage(ChatMessage.Sender.SYSTEM, text);
        messageHistory.add(sysMsg);
        if (historyRepository != null) {
            historyRepository.saveHistory(messageHistory);
        }
        notifyMessageAdded(sysMsg);
    }

    public synchronized void notifyMessageUpdated(ChatMessage message) {
        if (historyRepository != null) {
            historyRepository.saveHistory(messageHistory);
        }
        postToMain(() -> {
            for (ChatListener l : listeners) {
                l.onMessageUpdated(message);
            }
        });
    }

    /**
     * Deletes a specific message from history, active candidate (if matched), and persistence.
     * Excludes it permanently from future conversation context.
     * @return true if message was found and deleted, false otherwise
     */
    public synchronized boolean deleteMessage(ChatMessage message) {
        if (message == null) return false;
        return deleteMessageById(message.getId());
    }

    public synchronized boolean deleteMessageById(String messageId) {
        if (messageId == null) return false;

        boolean removed = false;
        int removedIndex = -1;
        ChatMessage removedMsg = null;
        for (int i = 0; i < messageHistory.size(); i++) {
            ChatMessage msg = messageHistory.get(i);
            if (msg != null && messageId.equals(msg.getId())) {
                removedIndex = i;
                removedMsg = msg;
                break;
            }
        }
        if (removedIndex >= 0) {
            messageHistory.remove(removedIndex);
            removed = true;
            if (contextManager != null) {
                contextManager.onMessageDeletedAt(removedIndex, messageHistory.size());
            }
            final String imagePath = removedMsg.getImageFilePath();
            if (imagePath != null && !imagePath.isEmpty()) {
                Executor exec = (chatExecutor != null) ? chatExecutor : Runnable::run;
                exec.execute(() -> ChatImageStorage.deleteImage(imagePath));
            }
        }

        if (removed) {
            // If the deleted message was the active candidate, clear it
            if (activeCandidate != null && (messageId.equals(activeCandidate.getMessageId())
                    || messageId.equals(activeCandidate.getId()))) {
                activeCandidate = null;
            }

            if (messageHistory.isEmpty()) {
                if (contextManager != null) {
                    contextManager.resetState();
                }
                initWelcomeMessage();
            }

            if (historyRepository != null) {
                historyRepository.saveHistory(messageHistory);
            }

            notifyHistoryReload();
        }

        return removed;
    }

    /**
     * Clears complete history, memory, and context state.
     * Ensures no stale context is sent to Gemini after reset.
     */
    public synchronized void clearHistory() {
        setLoading(false);
        notifyRetryState(null);
        messageHistory.clear();
        if (historyRepository != null) {
            historyRepository.clearHistory();
        }
        if (appContext != null) {
            // Idempotent with the repository-side cleanup
            Executor exec = (chatExecutor != null) ? chatExecutor : Runnable::run;
            exec.execute(() -> ChatImageStorage.clearAllImages(appContext));
        }
        if (memoryManager != null) {
            memoryManager.clearMemory();
        }
        if (contextManager != null) {
            contextManager.resetState();  // Reset compression tracking
        }
        activeCandidate = null;
        initWelcomeMessage();
        notifyHistoryReload();
    }

    private void setLoading(boolean loading) {
        this.isLoading = loading;
        postToMain(() -> {
            for (ChatListener l : listeners) {
                l.onLoadingStateChanged(loading);
            }
        });
    }

    private void notifyRetryState(String retryMessage) {
        postToMain(() -> {
            for (ChatListener l : listeners) {
                l.onRetryStateChanged(retryMessage);
            }
        });
    }

    private void notifyMessageAdded(ChatMessage message) {
        postToMain(() -> {
            for (ChatListener l : listeners) {
                l.onMessageAdded(message);
            }
        });
    }

    /**
     * Sends a photo message routed by ChatActionMode:
     * OFF = generic photo consultation (plain text), MEAL = food analysis (meal card),
     * TRAINING_MENU = training recipe generation from the image (recipe card).
     */
    public synchronized void sendPhotoMessage(byte[] imageBytes, String userPrompt) {
        if (imageBytes == null || imageBytes.length == 0 || isLoading) {
            return;
        }

        if (keyManager == null || !keyManager.hasValidKey()) {
            ChatMessage errMessage = new ChatMessage(
                    ChatMessage.Sender.SYSTEM,
                    "Gemini APIキーが設定されていません。右上の設定アイコンからAPIキーを登録してください。",
                    true
            );
            messageHistory.add(errMessage);
            if (historyRepository != null) {
                historyRepository.saveHistory(messageHistory);
            }
            notifyMessageAdded(errMessage);
            return;
        }

        ChatActionMode photoMode;
        synchronized (GeminiChatManager.this) {
            photoMode = GeminiChatManager.this.chatActionMode;
        }

        setLoading(true);
        String loadingText;
        String defaultPrompt;
        if (photoMode == ChatActionMode.MEAL) {
            loadingText = "食事写真を解析中...";
            defaultPrompt = "この食事の写真を解析して、内容と推定栄養素を教えてください。";
        } else if (photoMode == ChatActionMode.TRAINING_MENU) {
            loadingText = "画像からトレーニングメニューを解析中...";
            defaultPrompt = "この画像をもとにトレーニングメニューを作成してください。";
        } else {
            loadingText = "写真を解析中...";
            defaultPrompt = "この写真について教えてください。";
        }
        notifyRetryState(loadingText);

        Executor exec = (chatExecutor != null) ? chatExecutor : Runnable::run;
        exec.execute(() -> {
            try {
                String promptText = (userPrompt != null && !userPrompt.trim().isEmpty())
                        ? userPrompt.trim()
                        : defaultPrompt;

                ChatMessage userMessage = new ChatMessage(ChatMessage.Sender.USER, promptText);
                if (appContext != null) {
                    String savedPath = ChatImageStorage.saveJpeg(appContext, userMessage.getId(), imageBytes);
                    if (savedPath != null) {
                        userMessage.setImageFilePath(savedPath);
                    } else {
                        userMessage.setImageBase64(ImageUtils.encodeToBase64(imageBytes));
                    }
                } else {
                    // Unit test environment without Android Context (preserves GeminiChatThreadingUnitTest.test4)
                    userMessage.setImageBase64(ImageUtils.encodeToBase64(imageBytes));
                }
                synchronized (GeminiChatManager.this) {
                    messageHistory.add(userMessage);
                    if (historyRepository != null) {
                        historyRepository.saveHistory(messageHistory);
                    }
                }
                notifyMessageAdded(userMessage);

                GeminiClient.GeminiCallback photoCallback = new GeminiClient.GeminiCallback() {
                    @Override
                    public void onSuccess(String responseText) {
                        setLoading(false);
                        notifyRetryState(null);

                        try {
                            ChatMessage aiMessage;
                            if (photoMode == ChatActionMode.OFF) {
                                // OFF: plain natural-language reply, never a candidate card
                                String text = responseText != null ? responseText.trim() : "";
                                aiMessage = text.isEmpty()
                                        ? new ChatMessage(ChatMessage.Sender.SYSTEM, "写真への回答を取得できませんでした。再度お試しください。", true)
                                        : new ChatMessage(ChatMessage.Sender.AI, text);
                            } else {
                            GeminiResponseParser.ParsedResponse parsed = GeminiResponseParser.parse(responseText);
                            if (parsed.hasProposedMealRecord() && photoMode == ChatActionMode.MEAL) {
                                if (activeCandidate != null && activeCandidate.getType() == PendingCandidate.Type.MEAL) {
                                    activeCandidate.markDiscarded();
                                }
                                aiMessage = new ChatMessage(
                                        ChatMessage.Sender.AI,
                                        parsed.getMessageText().isEmpty() ? "食事内容と栄養素を推定しました。内容を確認し、食事記録として保存できます。" : parsed.getMessageText(),
                                        parsed.getProposedMealRecord()
                                );
                                PendingCandidate newCandidate = new PendingCandidate(aiMessage.getId(), parsed.getProposedMealRecord());
                                activeCandidate = newCandidate;
                                aiMessage.setCandidateId(newCandidate.getId());
                                aiMessage.setCandidateState(PendingCandidate.State.DRAFT);
                            } else if (parsed.hasProposedRecipe() && photoMode == ChatActionMode.TRAINING_MENU) {
                                if (activeCandidate != null && activeCandidate.getType() == PendingCandidate.Type.RECIPE) {
                                    activeCandidate.markDiscarded();
                                }
                                aiMessage = new ChatMessage(
                                        ChatMessage.Sender.AI,
                                        parsed.getMessageText().isEmpty() ? "画像からトレーニングメニューを作成しました。" : parsed.getMessageText(),
                                        parsed.getProposedRecipe()
                                );
                                PendingCandidate newCandidate = new PendingCandidate(aiMessage.getId(), parsed.getProposedRecipe());
                                activeCandidate = newCandidate;
                                aiMessage.setCandidateId(newCandidate.getId());
                                aiMessage.setCandidateState(PendingCandidate.State.DRAFT);
                            } else {
                                // MEAL / TRAINING_MENU always expect a structured card
                                String msgText = parsed.getMessageText() != null ? parsed.getMessageText().trim() : "";
                                if (parsed.getValidationError() != null
                                        || GeminiResponseParser.looksLikeRawJson(msgText)
                                        || msgText.isEmpty()) {
                                    String errText = (photoMode == ChatActionMode.TRAINING_MENU)
                                            ? "画像からのトレーニングメニュー生成に失敗しました。再度お試しください。"
                                            : "写真からの食事記録カード生成に失敗しました。再度お試しください。";
                                    aiMessage = new ChatMessage(ChatMessage.Sender.SYSTEM, errText, true);
                                } else {
                                    aiMessage = new ChatMessage(ChatMessage.Sender.AI, msgText);
                                }
                            }
                            }

                            synchronized (GeminiChatManager.this) {
                                messageHistory.add(aiMessage);
                                if (historyRepository != null) {
                                    historyRepository.saveHistory(messageHistory);
                                }
                            }
                            notifyMessageAdded(aiMessage);
                        } catch (Throwable t) {
                            Log.e(TAG, "Error handling photo response", t);
                            ChatMessage errMessage = new ChatMessage(ChatMessage.Sender.SYSTEM, "画像解析結果の処理中にエラーが発生しました: " + t.getMessage(), true);
                            synchronized (GeminiChatManager.this) {
                                messageHistory.add(errMessage);
                                if (historyRepository != null) {
                                    historyRepository.saveHistory(messageHistory);
                                }
                            }
                            notifyMessageAdded(errMessage);
                        }
                    }

                    @Override
                    public void onError(String errorMessage) {
                        setLoading(false);
                        notifyRetryState(null);
                        ChatMessage errMessage = new ChatMessage(ChatMessage.Sender.SYSTEM, errorMessage, true);
                        synchronized (GeminiChatManager.this) {
                            messageHistory.add(errMessage);
                            if (historyRepository != null) {
                                historyRepository.saveHistory(messageHistory);
                            }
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

                    @Override
                    public void onModelFallback(String fromModel, String toModel, String reason) {
                        notifyRetryState(GeminiModelManager.getDisplayName(fromModel) + " が混雑・制限中のため "
                                + GeminiModelManager.getDisplayName(toModel) + " へ切り替え中...");
                    }
                };

                if (photoMode == ChatActionMode.MEAL) {
                    geminiClient.analyzeFoodPhoto(imageBytes, "image/jpeg", promptText, photoCallback);
                } else {
                    ContextScope activeScope;
                    NutritionScope activeNutritionScope;
                    synchronized (GeminiChatManager.this) {
                        activeScope = GeminiChatManager.this.contextScope;
                        activeNutritionScope = GeminiChatManager.this.nutritionScope;
                    }
                    TrainingRecipe targetRecipe = resolveTargetRecipe(activeScope);
                    com.example.trigger_timer.ai.model.ConversationMemory memory = (memoryManager != null) ? memoryManager.getMemory() : null;

                    if (photoMode == ChatActionMode.TRAINING_MENU) {
                        String instruction = GeminiPromptBuilder.buildTrainingPhotoAnalysisPrompt(promptText, activeScope, targetRecipe, memory);
                        geminiClient.analyzeTrainingPhoto(imageBytes, "image/jpeg", promptText, instruction, photoCallback);
                    } else {
                        String nutritionContextText = null;
                        if (activeNutritionScope != NutritionScope.NONE && nutritionCompressor != null) {
                            String targetDate = getEffectiveNutritionDate();
                            if (targetDate != null) {
                                nutritionContextText = nutritionCompressor.buildCompactNutritionContext(targetDate);
                            }
                        }
                        String systemInstruction = GeminiPromptBuilder.buildSystemInstruction(
                                ChatActionMode.OFF, activeScope, targetRecipe, memory, activeNutritionScope, nutritionContextText);
                        geminiClient.analyzeGenericPhoto(imageBytes, "image/jpeg", promptText, systemInstruction, photoCallback);
                    }
                }
            } catch (Throwable t) {
                Log.e(TAG, "Unexpected error in sendPhotoMessage", t);
                setLoading(false);
                notifyRetryState(null);
                ChatMessage errMessage = new ChatMessage(ChatMessage.Sender.SYSTEM, "画像解析リクエストの送信中にエラーが発生しました: " + t.getMessage(), true);
                synchronized (GeminiChatManager.this) {
                    messageHistory.add(errMessage);
                    if (historyRepository != null) {
                        historyRepository.saveHistory(messageHistory);
                    }
                }
                notifyMessageAdded(errMessage);
            }
        });
    }

    /**
     * Resolves the referenced recipe for the given scope (falls back to NONE if the selected recipe was deleted).
     */
    private TrainingRecipe resolveTargetRecipe(ContextScope scope) {
        if (scope == ContextScope.CURRENT_RECIPE) {
            return (contextProvider != null) ? contextProvider.getCurrentRecipe() : null;
        }
        if (scope == ContextScope.SELECTED_RECIPE) {
            TrainingRecipe recipe = getSelectedRecipe();
            if (recipe == null) {
                setContextScope(ContextScope.NONE);
            }
            return recipe;
        }
        return null;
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

        // Prevent duplicate save
        if (activeCandidate != null && activeCandidate.getType() == PendingCandidate.Type.MEAL && activeCandidate.isConfirmed()) {
            addSystemNotification("「" + meal.getName() + "」はすでにカレンダーに保存済みです。");
            if (callback != null) {
                postToMain(() -> callback.onMealSaved(meal));
            }
            return;
        }

        if (meal.getDateString() == null || meal.getDateString().isEmpty()) {
            meal.setDateString(com.example.trigger_timer.model.MealRecord.formatDateString(System.currentTimeMillis()));
        }

        com.example.trigger_timer.manager.MealRepository.getInstance(appContext).saveMealRecord(meal, new com.example.trigger_timer.manager.MealRepository.OperationCallback() {
            @Override
            public void onSuccess() {
                message.setMealSaved(true);
                message.setCandidateState(PendingCandidate.State.CONFIRMED);
                if (activeCandidate != null && activeCandidate.getType() == PendingCandidate.Type.MEAL) {
                    activeCandidate.markConfirmed();
                }
                notifyMessageUpdated(message);
                if (historyRepository != null) {
                    historyRepository.saveHistory(messageHistory);
                }
                if (nutritionCompressor != null) {
                    nutritionCompressor.invalidateCacheForDate(meal.getDateString());
                }
                addSystemNotification("「" + meal.getName() + "」を" + meal.getDateString() + "の食事記録に保存しました。");
                if (callback != null) {
                    postToMain(() -> callback.onMealSaved(meal));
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
     * Confirms and saves an AI-proposed TrainingRecipe into RecipeManager.
     */
    public synchronized void confirmProposedRecipe(ChatMessage message, TrainingRecipe recipe) {
        if (recipe == null) return;

        // Prevent duplicate save
        if (activeCandidate != null && activeCandidate.getType() == PendingCandidate.Type.RECIPE && activeCandidate.isConfirmed()) {
            addSystemNotification("「" + recipe.getName() + "」はすでにレシピに追加済みです。");
            return;
        }

        if (recipeManager != null) {
            recipeManager.saveRecipe(recipe);
        }
        if (message != null) {
            message.setRecipeAdded(true);
            message.setCandidateState(PendingCandidate.State.CONFIRMED);
            notifyMessageUpdated(message);
        }
        if (activeCandidate != null && activeCandidate.getType() == PendingCandidate.Type.RECIPE) {
            activeCandidate.markConfirmed();
        }
        if (historyRepository != null) {
            historyRepository.saveHistory(messageHistory);
        }
        addSystemNotification("「" + recipe.getName() + "」をトレーニングレシピに追加しました。");
    }

    /**
     * Cancels an AI-proposed TrainingRecipe card (hides card on UI, but retains candidate in HIDDEN state for revision).
     */
    public synchronized void cancelProposedRecipe(ChatMessage message) {
        if (message == null) return;
        message.setRecipeCancelled(true);
        message.setCandidateState(PendingCandidate.State.HIDDEN);
        if (activeCandidate != null && activeCandidate.getType() == PendingCandidate.Type.RECIPE
                && (message.getId().equals(activeCandidate.getMessageId())
                || (message.getCandidateId() != null && message.getCandidateId().equals(activeCandidate.getId())))) {
            activeCandidate.markHidden();
        }
        notifyMessageUpdated(message);
        if (historyRepository != null) {
            historyRepository.saveHistory(messageHistory);
        }
    }

    /**
     * Cancels an AI-proposed MealRecord card (hides card on UI, but retains candidate in HIDDEN state for revision).
     */
    public synchronized void cancelProposedMeal(ChatMessage message) {
        if (message == null) return;
        message.setMealDiscarded(true);
        message.setCandidateState(PendingCandidate.State.HIDDEN);
        if (activeCandidate != null && activeCandidate.getType() == PendingCandidate.Type.MEAL
                && (message.getId().equals(activeCandidate.getMessageId())
                || (message.getCandidateId() != null && message.getCandidateId().equals(activeCandidate.getId())))) {
            activeCandidate.markHidden();
        }
        notifyMessageUpdated(message);
        if (historyRepository != null) {
            historyRepository.saveHistory(messageHistory);
        }
    }

    /**
     * Discards an AI-proposed MealRecord card (delegates to cancelProposedMeal).
     */
    public synchronized void discardProposedMeal(ChatMessage message) {
        cancelProposedMeal(message);
    }

    private void notifyHistoryReload() {
        postToMain(() -> {
            for (ChatListener l : listeners) {
                l.onHistoryReloaded();
            }
        });
    }
}
