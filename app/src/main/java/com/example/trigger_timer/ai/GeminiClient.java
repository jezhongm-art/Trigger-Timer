package com.example.trigger_timer.ai;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.example.trigger_timer.manager.GeminiKeyManager;
import com.example.trigger_timer.manager.GeminiModelManager;
import com.example.trigger_timer.model.ApiKeyEntry;
import com.example.trigger_timer.ai.ChatMessage;
import com.example.trigger_timer.ai.model.ConversationMemory;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.genai.Client;
import com.google.genai.errors.ApiException;
import com.google.genai.errors.GenAiIOException;
import com.google.genai.errors.ServerException;
import com.google.genai.types.ClientOptions;
import com.google.genai.types.Content;
import com.google.genai.types.GenerateContentConfig;
import com.google.genai.types.GenerateContentResponse;
import com.google.genai.types.HttpOptions;
import com.google.genai.types.Part;
import com.google.genai.types.ThinkingConfig;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.SSLException;

import okhttp3.OkHttpClient;

/**
 * Robust Gemini Client with Google GenAI SDK:
 * - Main model: gemini-3.5-flash-lite, manual advanced model: gemini-4-hydrogen
 * - Integrates with thread-safe multi-key auto-rotation on 429 / Quota Exhaustion
 * - Falls back to alternate model only when the active model fails across all keys
 * - Enforces Structured Output JSON schemas (responseJsonSchema) for recipe/meal cards
 */
public class GeminiClient {
    private static final String TAG = "GeminiClient";

    public static final String GEMINI_MODEL = GeminiModelManager.PRIMARY_MODEL;

    private static final int MAX_TRANSIENT_RETRIES = 1;
    private static final long INITIAL_RETRY_DELAY_MS = 1500L;

    // Request-level deadline & transport timeout constants (accommodates gemini-4-hydrogen reasoning)
    public static final long REQUEST_GLOBAL_DEADLINE_MS = 55_000L; // 55s total request budget
    public static final long MIN_ATTEMPT_REMAINING_MS = 3_000L;    // Minimum remaining budget to attempt another call
    private static final int TIMEOUT_MILLIS = 40_000;              // 40s SDK timeout
    private static final int CONNECT_TIMEOUT_SECONDS = 10;
    private static final int READ_TIMEOUT_SECONDS = 40;
    private static final int WRITE_TIMEOUT_SECONDS = 15;
    private static final int CALL_TIMEOUT_SECONDS = 50;

    private static class NamedThreadFactory implements java.util.concurrent.ThreadFactory {
        private final String prefix;
        private final java.util.concurrent.atomic.AtomicInteger count = new java.util.concurrent.atomic.AtomicInteger(1);

        NamedThreadFactory(String prefix) {
            this.prefix = prefix;
        }

        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, prefix + "-" + count.getAndIncrement());
            t.setDaemon(true);
            return t;
        }
    }

    private Executor chatExecutor = Executors.newFixedThreadPool(2, new NamedThreadFactory("gemini-chat"));
    private Executor compressionExecutor = Executors.newSingleThreadExecutor(new NamedThreadFactory("gemini-compression"));
    private Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Map<String, Client> clientCache = new ConcurrentHashMap<>();

    private GeminiKeyManager keyManager;
    private GeminiModelManager modelManager = GeminiModelManager.getInstance();
    private final ThreadLocal<FinalizedAiContext> activeFinalizedContext = new ThreadLocal<>();

    public interface GeminiCallback {
        void onSuccess(String responseText);
        void onError(String errorMessage);
        default void onRetry(int attempt, int maxRetries, long delayMs) {}
        default void onKeyRotated(String oldKeyName, String newKeyName, int keyIndex, int totalKeys) {}
        default void onModelFallback(String fromModel, String toModel, String reason) {}
    }

    public interface TestConnectionCallback {
        void onSuccess(String message);
        void onError(int httpStatusCode, String message);
    }

    public interface CompressionCallback {
        void onSuccess(ConversationMemory compressedMemory, int originalTokens, int compressedTokens);
        void onError(String errorMessage);
    }

    @FunctionalInterface
    public interface ContentCallableWithModel {
        GenerateContentResponse call(Client client, String rawKey, String model) throws Exception;
    }

    @FunctionalInterface
    private interface ContentCallable {
        GenerateContentResponse call(Client client, String rawKey) throws Exception;
    }

    public GeminiClient(Context context) {
        if (context != null) {
            this.keyManager = GeminiKeyManager.getInstance(context);
        }
        this.modelManager = GeminiModelManager.getInstance();
    }

    public GeminiClient() {
        this.modelManager = GeminiModelManager.getInstance();
    }

    public void setKeyManager(GeminiKeyManager keyManager) {
        this.keyManager = keyManager;
    }

    public void setModelManager(GeminiModelManager modelManager) {
        this.modelManager = modelManager;
    }

    /**
     * Backward-compatible setter that sets both chat and compression executors (e.g. for tests).
     */
    public void setExecutor(Executor executor) {
        this.chatExecutor = executor;
        this.compressionExecutor = executor;
    }

    public void setChatExecutor(Executor chatExecutor) {
        this.chatExecutor = chatExecutor;
    }

    public Executor getChatExecutor() {
        return chatExecutor;
    }

    public void setCompressionExecutor(Executor compressionExecutor) {
        this.compressionExecutor = compressionExecutor;
    }

    public Executor getCompressionExecutor() {
        return compressionExecutor;
    }

    public void shutdown() {
        if (chatExecutor instanceof ExecutorService) {
            ((ExecutorService) chatExecutor).shutdown();
        }
        if (compressionExecutor instanceof ExecutorService) {
            ((ExecutorService) compressionExecutor).shutdown();
        }
    }

    public void setMainHandler(Handler mainHandler) {
        this.mainHandler = mainHandler;
    }

    private void postCallback(Runnable r) {
        if (r == null) return;
        try {
            if (mainHandler == null || Looper.getMainLooper() == null || !mainHandler.post(r)) {
                r.run();
            }
        } catch (Throwable t) {
            r.run();
        }
    }

    public GeminiModelManager getModelManager() {
        return modelManager;
    }

    /**
     * Obtains or creates a cached Google GenAI SDK Client instance for the specified API key.
     */
    private Client getOrInitClient(String apiKey) {
        if (apiKey == null || apiKey.trim().isEmpty()) {
            return null;
        }
        String cleanKey = apiKey.trim();
        return clientCache.computeIfAbsent(cleanKey, k -> {
            Log.d(TAG, "Initializing Google GenAI SDK Client for key hash=" + k.hashCode());

            OkHttpClient customHttpClient = new OkHttpClient.Builder()
                    .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .writeTimeout(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(true)
                    .build();

            ClientOptions clientOptions = ClientOptions.builder()
                    .customHttpClient(customHttpClient)
                    .build();

            HttpOptions httpOptions = HttpOptions.builder()
                    .timeout(TIMEOUT_MILLIS) // SDK applies this in milliseconds
                    .build();

            return Client.builder()
                    .apiKey(k)
                    .httpOptions(httpOptions)
                    .clientOptions(clientOptions)
                    .build();
        });
    }

    /**
     * Minimal connection test for an arbitrary raw API key (for verification before saving).
     */
    /**
     * Connection test for an API key. Attempts PRIMARY_MODEL first, falling back to lower models if needed.
     */
    public void testConnection(String apiKey, TestConnectionCallback callback) {
        if (apiKey == null || apiKey.trim().isEmpty()) {
            if (callback != null) {
                mainHandler.post(() -> callback.onError(0, "APIキーが入力されていません。"));
            }
            return;
        }

        Executor targetExecutor = chatExecutor != null ? chatExecutor : Runnable::run;
        targetExecutor.execute(() -> {
            long startTime = System.currentTimeMillis();
            List<String> modelsToTest = (modelManager != null) ? modelManager.getCandidateModels() : Collections.singletonList(GEMINI_MODEL);
            for (int i = 0; i < modelsToTest.size(); i++) {
                String model = modelsToTest.get(i);
                try {
                    Client client = getOrInitClient(apiKey);
                    if (client == null) {
                        if (callback != null) {
                            mainHandler.post(() -> callback.onError(0, "Clientの初期化に失敗しました。"));
                        }
                        return;
                    }

                    Log.i(TAG, "[GeminiModel] test_connection_start: model=" + model);

                    GenerateContentConfig config = buildConfigForModel(model, null, false, null, true);

                    GenerateContentResponse response = client.models.generateContent(
                            model,
                            "Hello",
                            config
                    );

                    long durationMs = System.currentTimeMillis() - startTime;
                    if (response != null && response.text() != null) {
                        Log.i(TAG, "[GeminiModel] test_connection_success: model=" + model + ", elapsedMs=" + durationMs);
                        if (callback != null) {
                            final String selected = (modelManager != null) ? modelManager.getSelectedModel() : GEMINI_MODEL;
                            final String msg = selected.equals(model)
                                    ? GeminiModelManager.getDisplayName(model) + " への接続に成功しました（正常）"
                                    : GeminiModelManager.getDisplayName(selected) + "が一時的に利用不可のため、Fallbackモデル（" + GeminiModelManager.getDisplayName(model) + "）で接続確認しました。";
                            mainHandler.post(() -> callback.onSuccess(msg));
                        }
                        return;
                    } else {
                        Log.w(TAG, "[GeminiModel] test_connection_empty: model=" + model + ", elapsedMs=" + durationMs);
                        if (callback != null) {
                            mainHandler.post(() -> callback.onError(0, "Geminiから空のレスポンスを受信しました。"));
                        }
                        return;
                    }
                } catch (Exception e) {
                    int code = extractStatusCode(e);
                    if (i < modelsToTest.size() - 1 && GeminiModelManager.isModelFallbackEligible(e)) {
                        Log.w(TAG, "[GeminiModel] test_connection_fallback: model=" + model + " failed (code=" + code + "), trying next model.");
                        continue;
                    }
                    long durationMs = System.currentTimeMillis() - startTime;
                    String msg = classifyExceptionMessage(e);
                    Log.e(TAG, "[GeminiModel] test_connection_failure: model=" + model + ", elapsedMs=" + durationMs + ", code=" + code, e);
                    if (callback != null) {
                        mainHandler.post(() -> callback.onError(code, msg));
                    }
                    return;
                }
            }
        });
    }

    /**
     * Sends a finalized context chat request to Gemini with automatic key rotation and model fallback.
     */
    public void generateChatContent(FinalizedAiContext context, GeminiCallback callback) {
        if (context == null) {
            throw new IllegalArgumentException("FinalizedAiContext cannot be null");
        }
        activeFinalizedContext.set(context);
        try {
            generateChatContent(context.getSystemInstruction(), context.getBudgetedMessages(), context.getUserMessage(), callback);
        } finally {
            activeFinalizedContext.remove();
        }
    }

    /**
     * Sends a conversational chat request to Gemini with automatic key rotation and model fallback.
     */
    public void generateChatContent(String systemInstruction,
                                    List<ChatMessage> conversationHistory,
                                    String newUserMessage,
                                    GeminiCallback callback) {

        FinalizedAiContext finalizedContext = activeFinalizedContext.get();
        List<Content> contents;
        int estTokens;
        String effectiveInstruction;

        if (finalizedContext != null) {
            contents = finalizedContext.getContents();
            estTokens = finalizedContext.getEstimatedTokens();
            effectiveInstruction = finalizedContext.getSystemInstruction();
        } else {
            contents = buildContentList(conversationHistory, newUserMessage);
            effectiveInstruction = systemInstruction;
            estTokens = ConversationCompressionManager.estimateTokens(systemInstruction, conversationHistory, newUserMessage);
        }

        boolean hasRecipe = (effectiveInstruction != null && effectiveInstruction.contains("参照中のトレーニングレシピ"));

        long startTime = System.currentTimeMillis();
        long deadlineEpochMs = startTime + REQUEST_GLOBAL_DEADLINE_MS;

        executeWithModelFallbackAndKeyRotation(
                "chat",
                (client, rawKey, model) -> executeWithRetry(
                        client,
                        model,
                        contents,
                        buildConfigForModel(model, effectiveInstruction, false, null, false),
                        callback,
                        deadlineEpochMs
                ),
                callback,
                startTime,
                estTokens,
                hasRecipe,
                contents.size(),
                false
        );
    }

    /**
     * Backward-compatible overload for generateChatContent.
     */
    public void generateChatContent(String apiKey,
                                    String systemInstruction,
                                    List<ChatMessage> conversationHistory,
                                    String newUserMessage,
                                    GeminiCallback callback) {
        generateChatContent(systemInstruction, conversationHistory, newUserMessage, callback);
    }

    /**
     * Sends a finalized context recipe generation request with Structured Output JSON.
     */
    public void generateRecipeContent(FinalizedAiContext context, GeminiCallback callback) {
        if (context == null) {
            throw new IllegalArgumentException("FinalizedAiContext cannot be null");
        }
        activeFinalizedContext.set(context);
        try {
            generateRecipeContent(context.getSystemInstruction(), context.getBudgetedMessages(), context.getUserMessage(), callback);
        } finally {
            activeFinalizedContext.remove();
        }
    }

    /**
     * Sends a recipe generation request with Structured Output JSON, automatic key rotation and model fallback.
     */
    public void generateRecipeContent(String systemInstruction,
                                      List<ChatMessage> conversationHistory,
                                      String newUserMessage,
                                      GeminiCallback callback) {

        FinalizedAiContext finalizedContext = activeFinalizedContext.get();
        List<Content> contents;
        int estTokens;
        String effectiveInstruction;

        if (finalizedContext != null) {
            contents = finalizedContext.getContents();
            estTokens = finalizedContext.getEstimatedTokens();
            effectiveInstruction = finalizedContext.getSystemInstruction();
        } else {
            contents = buildContentList(conversationHistory, newUserMessage);
            effectiveInstruction = systemInstruction;
            estTokens = ConversationCompressionManager.estimateTokens(systemInstruction, conversationHistory, newUserMessage);
        }

        ImmutableMap<String, Object> recipeSchema = buildRecipeResponseSchema();

        long startTime = System.currentTimeMillis();
        long deadlineEpochMs = startTime + REQUEST_GLOBAL_DEADLINE_MS;

        executeWithModelFallbackAndKeyRotation(
                "recipe",
                (client, rawKey, model) -> executeWithRetry(
                        client,
                        model,
                        contents,
                        buildConfigForModel(model, effectiveInstruction, true, recipeSchema, true),
                        callback,
                        deadlineEpochMs
                ),
                callback,
                startTime,
                estTokens,
                true,
                contents.size(),
                false
        );
    }

    /**
     * Backward-compatible overload for generateRecipeContent.
     */
    public void generateRecipeContent(String apiKey,
                                      String systemInstruction,
                                      List<ChatMessage> conversationHistory,
                                      String newUserMessage,
                                      GeminiCallback callback) {
        generateRecipeContent(systemInstruction, conversationHistory, newUserMessage, callback);
    }

    /**
     * Sends a finalized context natural language meal analysis request.
     */
    public void generateMealAnalysisContent(FinalizedAiContext context, GeminiCallback callback) {
        if (context == null) {
            throw new IllegalArgumentException("FinalizedAiContext cannot be null");
        }
        activeFinalizedContext.set(context);
        try {
            generateMealAnalysisContent(context.getSystemInstruction(), context.getBudgetedMessages(), context.getUserMessage(), callback);
        } finally {
            activeFinalizedContext.remove();
        }
    }

    /**
     * Sends a natural language meal analysis request with Structured Output JSON,
     * automatic key rotation and model fallback.
     */
    public void generateMealAnalysisContent(String systemInstruction,
                                            List<ChatMessage> conversationHistory,
                                            String newUserMessage,
                                            GeminiCallback callback) {

        FinalizedAiContext finalizedContext = activeFinalizedContext.get();
        List<Content> contents;
        int estTokens;
        String effectiveInstruction;

        if (finalizedContext != null) {
            contents = finalizedContext.getContents();
            estTokens = finalizedContext.getEstimatedTokens();
            effectiveInstruction = finalizedContext.getSystemInstruction();
        } else {
            contents = buildContentList(conversationHistory, newUserMessage);
            effectiveInstruction = systemInstruction;
            estTokens = ConversationCompressionManager.estimateTokens(systemInstruction, conversationHistory, newUserMessage);
        }

        ImmutableMap<String, Object> mealSchema = buildMealResponseSchema();

        long startTime = System.currentTimeMillis();
        long deadlineEpochMs = startTime + REQUEST_GLOBAL_DEADLINE_MS;

        executeWithModelFallbackAndKeyRotation(
                "meal_analysis",
                (client, rawKey, model) -> executeWithRetry(
                        client,
                        model,
                        contents,
                        buildConfigForModel(model, effectiveInstruction, true, mealSchema, true),
                        callback,
                        deadlineEpochMs
                ),
                callback,
                startTime,
                estTokens,
                false,
                contents.size(),
                false
        );
    }

    /**
     * Sends a food photo multimodal analysis request with Structured Output JSON,
     * automatic key rotation and model fallback.
     */
    public void analyzeFoodPhoto(byte[] imageBytes,
                                 String mimeType,
                                 String userPrompt,
                                 GeminiCallback callback) {

        executePhotoAnalysis("food_photo_analysis", imageBytes, mimeType,
                GeminiPromptBuilder.buildFoodPhotoAnalysisPrompt(userPrompt),
                null, true, buildMealResponseSchema(), false, callback);
    }

    /**
     * Sends a generic photo consultation request (ChatActionMode.OFF): natural language reply,
     * no JSON mode and no response schema.
     */
    public void analyzeGenericPhoto(byte[] imageBytes,
                                    String mimeType,
                                    String userPrompt,
                                    String systemInstruction,
                                    GeminiCallback callback) {
        executePhotoAnalysis("generic_photo_analysis", imageBytes, mimeType,
                GeminiPromptBuilder.buildGenericPhotoPrompt(ChatActionMode.OFF, userPrompt),
                systemInstruction, false, null, false, callback);
    }

    /**
     * Sends a training-menu photo analysis request (ChatActionMode.TRAINING_MENU) with
     * Structured Output JSON constrained by the recipe schema.
     */
    public void analyzeTrainingPhoto(byte[] imageBytes,
                                     String mimeType,
                                     String userPrompt,
                                     String promptInstruction,
                                     GeminiCallback callback) {
        String prompt = (promptInstruction != null && !promptInstruction.trim().isEmpty())
                ? promptInstruction
                : GeminiPromptBuilder.buildTrainingPhotoAnalysisPrompt(userPrompt, ContextScope.NONE, null, null);
        executePhotoAnalysis("training_photo_analysis", imageBytes, mimeType,
                prompt, null, true, buildRecipeResponseSchema(), true, callback);
    }

    /**
     * Shared multimodal pipeline: empty check, MIME fallback, global deadline, model fallback and key rotation.
     */
    private void executePhotoAnalysis(String operationName,
                                      byte[] imageBytes,
                                      String mimeType,
                                      String prompt,
                                      String systemInstruction,
                                      boolean structured,
                                      ImmutableMap<String, Object> schema,
                                      boolean hasRecipeContext,
                                      GeminiCallback callback) {
        if (imageBytes == null || imageBytes.length == 0) {
            postError(callback, "画像データが空です。写真を選択し直してください。");
            return;
        }

        String actualMime = (mimeType != null && !mimeType.trim().isEmpty()) ? mimeType.trim() : "image/jpeg";

        List<Content> contents = new ArrayList<>();
        contents.add(Content.fromParts(
                Part.fromBytes(imageBytes, actualMime),
                Part.fromText(prompt)
        ));

        int estTokens = 1500;

        long startTime = System.currentTimeMillis();
        long deadlineEpochMs = startTime + REQUEST_GLOBAL_DEADLINE_MS;

        executeWithModelFallbackAndKeyRotation(
                operationName,
                (client, rawKey, model) -> executeWithRetry(
                        client,
                        model,
                        contents,
                        buildConfigForModel(model, systemInstruction, structured, schema, structured),
                        callback,
                        deadlineEpochMs
                ),
                callback,
                startTime,
                estTokens,
                hasRecipeContext,
                1,
                false
        );
    }

    /**
     * Builds GenerateContentConfig tailored per model.
     * - gemini-3.5-flash-lite omits thinkingConfig (defaults to minimal thinking; avoids 400 errors).
     * - gemini-4-hydrogen uses thinkingLevel "medium" for chat and "low" for structured JSON tasks.
     */
    public static GenerateContentConfig buildConfigForModel(String model,
                                                            String systemInstruction,
                                                            boolean jsonMode,
                                                            ImmutableMap<String, Object> responseJsonSchema,
                                                            boolean isStructuredTask) {
        GenerateContentConfig.Builder configBuilder = GenerateContentConfig.builder();
        if (jsonMode) {
            configBuilder.responseMimeType("application/json");
        }
        if (responseJsonSchema != null) {
            configBuilder.responseJsonSchema(responseJsonSchema);
        }
        if (GeminiModelManager.supportsThinkingLevel(model)) {
            String level = isStructuredTask ? "low" : "medium";
            configBuilder.thinkingConfig(ThinkingConfig.builder().thinkingLevel(level).build());
        }
        if (systemInstruction != null && !systemInstruction.trim().isEmpty()) {
            configBuilder.systemInstruction(
                    Content.fromParts(Part.fromText(systemInstruction.trim()))
            );
        }
        return configBuilder.build();
    }

    /**
     * Strict JSON Schema for training recipe card generation.
     */
    public static ImmutableMap<String, Object> buildRecipeResponseSchema() {
        ImmutableMap<String, Object> setSchema = ImmutableMap.of(
                "type", "object",
                "properties", ImmutableMap.of(
                        "setNumber", ImmutableMap.of("type", "integer"),
                        "intervalAfterSeconds", ImmutableMap.of("type", "integer")
                ),
                "required", ImmutableList.of("setNumber", "intervalAfterSeconds")
        );
        ImmutableMap<String, Object> exerciseSchema = ImmutableMap.of(
                "type", "object",
                "properties", ImmutableMap.of(
                        "name", ImmutableMap.of("type", "string"),
                        "sets", ImmutableMap.of("type", "array", "items", setSchema)
                ),
                "required", ImmutableList.of("name", "sets")
        );
        ImmutableMap<String, Object> recipeSchema = ImmutableMap.of(
                "type", "object",
                "properties", ImmutableMap.of(
                        "name", ImmutableMap.of("type", "string"),
                        "description", ImmutableMap.of("type", "string"),
                        "exercises", ImmutableMap.of("type", "array", "items", exerciseSchema)
                ),
                "required", ImmutableList.of("name", "exercises")
        );
        return ImmutableMap.of(
                "type", "object",
                "properties", ImmutableMap.of(
                        "action", ImmutableMap.of("type", "string", "enum", ImmutableList.of("create_recipe", "chat")),
                        "message", ImmutableMap.of("type", "string"),
                        "recipe", recipeSchema
                ),
                "required", ImmutableList.of("action", "message", "recipe")
        );
    }

    /**
     * Strict JSON Schema for meal analysis card generation (allows action="chat" for clarification).
     */
    public static ImmutableMap<String, Object> buildMealResponseSchema() {
        ImmutableMap<String, Object> foodItemSchema = ImmutableMap.of(
                "type", "object",
                "properties", ImmutableMap.<String, Object>builder()
                        .put("name", ImmutableMap.of("type", "string"))
                        .put("portion", ImmutableMap.of("type", "string"))
                        .put("calories", ImmutableMap.of("type", "number"))
                        .put("protein", ImmutableMap.of("type", "number"))
                        .put("fat", ImmutableMap.of("type", "number"))
                        .put("carbohydrates", ImmutableMap.of("type", "number"))
                        .build(),
                "required", ImmutableList.of("name", "calories")
        );
        ImmutableMap<String, Object> mealSchema = ImmutableMap.of(
                "type", "object",
                "properties", ImmutableMap.<String, Object>builder()
                        .put("name", ImmutableMap.of("type", "string"))
                        .put("dateString", ImmutableMap.of("type", "string"))
                        .put("mealType", ImmutableMap.of("type", "string", "enum", ImmutableList.of("BREAKFAST", "LUNCH", "DINNER", "SNACK", "OTHER")))
                        .put("calories", ImmutableMap.of("type", "number"))
                        .put("protein", ImmutableMap.of("type", "number"))
                        .put("fat", ImmutableMap.of("type", "number"))
                        .put("carbohydrates", ImmutableMap.of("type", "number"))
                        .put("fiber", ImmutableMap.of("type", "number"))
                        .put("sugar", ImmutableMap.of("type", "number"))
                        .put("salt", ImmutableMap.of("type", "number"))
                        .put("sourceType", ImmutableMap.of("type", "string"))
                        .put("estimationNote", ImmutableMap.of("type", "string"))
                        .put("foodItems", ImmutableMap.of("type", "array", "items", foodItemSchema))
                        .build(),
                "required", ImmutableList.of("name", "mealType", "calories", "foodItems")
        );
        return ImmutableMap.of(
                "type", "object",
                "properties", ImmutableMap.of(
                        "action", ImmutableMap.of("type", "string", "enum", ImmutableList.of("analyze_meal", "chat")),
                        "message", ImmutableMap.of("type", "string"),
                        "meal", mealSchema
                ),
                "required", ImmutableList.of("action", "message")
        );
    }

    /**
     * Core execution pipeline combining 2-tier model fallback with API key rotation:
     * 1. Iterates through candidate models (gemini-3.5-flash-lite / gemini-4-hydrogen, starting from the active selection).
     * 2. For each model, attempts all available enabled API keys in round-robin fashion.
     * 3. On 429: Rotates API keys on the SAME model first to preserve the active model.
     * 4. On 503 / Timeout: Executes transient retry on same key, then key rotation, and only falls back if all keys fail.
     * 5. On 404 Model Not Found: Directly transitions to the alternate model.
     * 6. On Application bugs (400 Bad Request, NPE, etc.) or Network offline: Terminates immediately without fallback.
     * 7. Cooldown applied to failed models so subsequent requests temporarily skip them; reverts to the preferred model when cooldown expires.
     */
    public void executeWithModelFallbackAndKeyRotation(String operationName,
                                                       ContentCallableWithModel callable,
                                                       GeminiCallback callback,
                                                       long startTime,
                                                       int estTokens,
                                                       boolean hasRecipeContext,
                                                       int historyCount) {
        executeWithModelFallbackAndKeyRotation(
                operationName,
                callable,
                callback,
                startTime,
                estTokens,
                hasRecipeContext,
                historyCount,
                false
        );
    }

    /**
     * Core execution pipeline combining 2-tier model fallback with API key rotation:
     * 1. Iterates through candidate models (gemini-3.5-flash-lite / gemini-4-hydrogen, starting from the active selection).
     * 2. For each model, attempts all available enabled API keys in round-robin fashion.
     * 3. On 429: Rotates API keys on the SAME model first to preserve the active model.
     * 4. On 503 / Timeout: Long timeouts rotate key on same model without same-key retry; transient 503 has bounded retry.
     * 5. On 404 Model Not Found: Directly transitions to the alternate model.
     * 6. On Application bugs (400 Bad Request, NPE, etc.) or Network offline: Terminates immediately without fallback.
     * 7. Cooldown applied to failed models so subsequent requests temporarily skip them; reverts to the preferred model when cooldown expires.
     * 8. Request-level global deadline strictly dominates all retries, key rotations, and model fallbacks.
     * 9. Compression state is isolated (isolateState=true) so background failures never pollute foreground chat keys/models.
     */
    public void executeWithModelFallbackAndKeyRotation(String operationName,
                                                       ContentCallableWithModel callable,
                                                       GeminiCallback callback,
                                                       long startTime,
                                                       int estTokens,
                                                       boolean hasRecipeContext,
                                                       int historyCount,
                                                       boolean isolateState) {

        final AtomicBoolean terminalCalled = new AtomicBoolean(false);

        if (keyManager == null || !keyManager.hasValidKey()) {
            postError(callback, "Gemini APIキーが設定されていません。設定画面からAPIキーを入力してください。", terminalCalled);
            return;
        }

        final long deadlineEpochMs = startTime + REQUEST_GLOBAL_DEADLINE_MS;

        Executor targetExecutor = isolateState ? compressionExecutor : chatExecutor;
        if (targetExecutor == null) {
            targetExecutor = Runnable::run;
        }

        targetExecutor.execute(() -> {
            try {
                List<String> candidateModels = (modelManager != null)
                        ? (isolateState ? modelManager.getBackgroundCandidateModels() : modelManager.getCandidateModels())
                        : Collections.singletonList(GEMINI_MODEL);

                if (candidateModels == null || candidateModels.isEmpty()) {
                    candidateModels = Collections.singletonList(GEMINI_MODEL);
                }

                int availableKeyCount = keyManager.getEnabledKeyCount();
                if (availableKeyCount <= 0) {
                    postError(callback, "有効なGemini APIキーがありません。設定を確認してください。", terminalCalled);
                    return;
                }

                Set<String> triedModels = new HashSet<>();

                for (String currentModel : candidateModels) {
                    // Check deadline before starting model
                    long remainingMs = deadlineEpochMs - System.currentTimeMillis();
                    if (remainingMs < MIN_ATTEMPT_REMAINING_MS) {
                        Log.w(TAG, String.format("[Gemini] Global deadline exceeded before model %s (%dms remaining).", currentModel, remainingMs));
                        postError(callback, "AIからの応答に時間がかかっています（タイムアウト）。通信環境を確認のうえ再送してください。", terminalCalled);
                        return;
                    }

                    triedModels.add(currentModel);
                    Log.i(TAG, "[GeminiModel] request_start model=" + currentModel);

                    Set<String> triedKeyIdsForThisModel = new HashSet<>();
                    ApiKeyEntry currentKey = keyManager.getActiveKeyEntry();

                    boolean shouldFallbackToNextModel = false;
                    String modelFailureReason = null;

                    while (currentKey != null && triedKeyIdsForThisModel.size() < availableKeyCount) {
                        // Check deadline before starting key attempt
                        remainingMs = deadlineEpochMs - System.currentTimeMillis();
                        if (remainingMs < MIN_ATTEMPT_REMAINING_MS) {
                            Log.w(TAG, String.format("[Gemini] Global deadline exceeded before key attempt (%dms remaining).", remainingMs));
                            postError(callback, "AIからの応答に時間がかかっています（タイムアウト）。通信環境を確認のうえ再送してください。", terminalCalled);
                            return;
                        }

                        triedKeyIdsForThisModel.add(currentKey.getId());
                        int keyIndex = keyManager.getKeyIndex(currentKey.getId());

                        String rawKey;
                        try {
                            rawKey = keyManager.getOrDecryptKey(currentKey);
                        } catch (Exception e) {
                            Log.w(TAG, "Failed to decrypt key: " + currentKey.getId(), e);
                            currentKey = keyManager.rotateToNextKey(currentKey.getId(), triedKeyIdsForThisModel);
                            continue;
                        }

                        if (rawKey == null || rawKey.trim().isEmpty()) {
                            currentKey = keyManager.rotateToNextKey(currentKey.getId(), triedKeyIdsForThisModel);
                            continue;
                        }

                        Log.i(TAG, String.format(
                                "[GeminiKeyManager] requestStart activeKeyIndex=%d availableKeyCount=%d (model=%s, historyCount=%d, tokensEst=%d, recipe=%b, op=%s, isolated=%b)",
                                keyIndex, availableKeyCount, currentModel, historyCount, estTokens, hasRecipeContext, operationName, isolateState));

                        Client client;
                        try {
                            client = getOrInitClient(rawKey);
                        } catch (Exception e) {
                            Log.w(TAG, "Failed to initialize client for key", e);
                            currentKey = keyManager.rotateToNextKey(currentKey.getId(), triedKeyIdsForThisModel);
                            continue;
                        }

                        if (client == null) {
                            currentKey = keyManager.rotateToNextKey(currentKey.getId(), triedKeyIdsForThisModel);
                            continue;
                        }

                        try {
                            GenerateContentResponse response = callable.call(client, rawKey, currentModel);
                            long durationMs = System.currentTimeMillis() - startTime;

                            if (response != null && response.text() != null && !response.text().trim().isEmpty()) {
                                String aiText = response.text().trim();
                                if (!isolateState) {
                                    keyManager.onKeySuccess(currentKey.getId());
                                    if (modelManager != null) {
                                        modelManager.onModelSuccess(currentModel);
                                    }
                                }
                                Log.i(TAG, String.format(
                                        "[Gemini] response_success: elapsedMs=%d, responseLength=%d, keyIndex=%d, model=%s",
                                        durationMs, aiText.length(), keyIndex, currentModel));
                                postSuccess(callback, aiText, terminalCalled);
                                return;
                            } else {
                                Log.w(TAG, String.format("[Gemini] request_empty_response: elapsedMs=%d, keyIndex=%d, model=%s",
                                        durationMs, keyIndex, currentModel));
                                postError(callback, "AIの応答を処理できませんでした（空の応答）。", terminalCalled);
                                return;
                            }

                        } catch (Exception e) {
                            long durationMs = System.currentTimeMillis() - startTime;
                            int code = extractStatusCode(e);
                            Throwable root = getRootCause(e);

                            // 1. Application Bug Check (NEVER fallback or rotate)
                            if (GeminiModelManager.isApplicationBug(e)) {
                                Log.e(TAG, String.format("[Gemini] Application error detected (no fallback): %s (%s)",
                                        e.getClass().getSimpleName(), e.getMessage()), e);
                                postError(callback, classifyExceptionMessage(e), terminalCalled);
                                return;
                            }

                            // 2. Network Disconnected Check (NEVER fallback or rotate)
                            if (GeminiModelManager.isNetworkDisconnected(e)) {
                                Log.e(TAG, String.format("[Gemini] Network offline error detected (no fallback): %s (%s)",
                                        root.getClass().getSimpleName(), root.getMessage()), e);
                                postError(callback, classifyExceptionMessage(e), terminalCalled);
                                return;
                            }

                            // 3. 429 Rate Limit / Quota Exhaustion Check -> Rotate API Key on SAME model!
                            if (isRateLimitOrQuotaExhausted(e)) {
                                if (!isolateState) {
                                    long retryAfterMs = GeminiKeyManager.parseRetryAfterMs(e.getMessage());
                                    keyManager.markRateLimited(currentKey.getId(), retryAfterMs);
                                }

                                // Check remaining deadline before key rotation
                                if (deadlineEpochMs - System.currentTimeMillis() < MIN_ATTEMPT_REMAINING_MS) {
                                    Log.w(TAG, "[Gemini] Deadline exceeded on 429. Terminating.");
                                    postError(callback, "AIからの応答に時間がかかっています（タイムアウト）。通信環境を確認のうえ再送してください。", terminalCalled);
                                    return;
                                }

                                ApiKeyEntry nextKey = keyManager.rotateToNextKey(currentKey.getId(), triedKeyIdsForThisModel);
                                if (nextKey != null) {
                                    int nextIndex = keyManager.getKeyIndex(nextKey.getId());
                                    Log.i(TAG, String.format(
                                            "[GeminiKeyManager] retry keyIndex=%d (rotated from=%d) on model=%s",
                                            nextIndex, keyIndex, currentModel));

                                    final String oldName = currentKey.getName();
                                    final String newName = nextKey.getName();
                                    postCallback(() -> {
                                        if (callback != null) {
                                            callback.onKeyRotated(oldName, newName, nextIndex, availableKeyCount);
                                        }
                                    });

                                    currentKey = nextKey;
                                    continue; // Retry with next key on current model!
                                } else {
                                    Log.w(TAG, String.format(
                                            "[GeminiModel] All %d available API keys exhausted with 429 for model=%s",
                                            availableKeyCount, currentModel));
                                    shouldFallbackToNextModel = true;
                                    modelFailureReason = "全APIキーでレートリミット（429）発生";
                                    break; // Break key loop to fallback to next model
                                }
                            }

                            // 4. 404 Model Not Found
                            if (code == 404) {
                                Log.w(TAG, String.format(
                                        "[GeminiModel] Model %s not found (HTTP 404). Initiating fallback.", currentModel));
                                shouldFallbackToNextModel = true;
                                modelFailureReason = "モデル未検出 (HTTP 404)";
                                break;
                            }

                            // 5. Timeout (SocketTimeoutException / 408) OR 503 / 502 / 504 / ServerException
                            boolean isTimeout = isTimeoutException(e);
                            if (code == 503 || code == 502 || code == 504 || isTimeout || e instanceof ServerException) {
                                // Check remaining deadline before rotating key
                                if (deadlineEpochMs - System.currentTimeMillis() < MIN_ATTEMPT_REMAINING_MS) {
                                    Log.w(TAG, "[Gemini] Deadline exceeded on timeout/server error. Terminating.");
                                    postError(callback, "AIからの応答に時間がかかっています（タイムアウト）。通信環境を確認のうえ再送してください。", terminalCalled);
                                    return;
                                }

                                ApiKeyEntry nextKey = keyManager.rotateToNextKey(currentKey.getId(), triedKeyIdsForThisModel);
                                if (nextKey != null) {
                                    int nextIndex = keyManager.getKeyIndex(nextKey.getId());
                                    Log.i(TAG, String.format("[GeminiKeyManager] retry keyIndex=%d on %s for model=%s",
                                            nextIndex, (isTimeout ? "timeout" : "server error"), currentModel));

                                    final String oldName = currentKey.getName();
                                    final String newName = nextKey.getName();
                                    postCallback(() -> {
                                        if (callback != null) {
                                            callback.onKeyRotated(oldName, newName, nextIndex, availableKeyCount);
                                        }
                                    });

                                    currentKey = nextKey;
                                    continue;
                                } else {
                                    shouldFallbackToNextModel = true;
                                    modelFailureReason = isTimeout ? "モデル応答タイムアウト" : ("サーバー混雑またはタイムアウト (HTTP " + code + ")");
                                    break;
                                }
                            }

                            // 6. 401 / 403 Auth Error -> Key Rotation first
                            if (code == 401 || code == 403) {
                                ApiKeyEntry nextKey = keyManager.rotateToNextKey(currentKey.getId(), triedKeyIdsForThisModel);
                                if (nextKey != null) {
                                    currentKey = nextKey;
                                    continue;
                                } else {
                                    postError(callback, classifyExceptionMessage(e), terminalCalled);
                                    return;
                                }
                            }

                            // 7. General Model Fallback Check
                            if (GeminiModelManager.isModelFallbackEligible(e)) {
                                shouldFallbackToNextModel = true;
                                modelFailureReason = e.getMessage();
                                break;
                            } else {
                                postError(callback, classifyExceptionMessage(e), terminalCalled);
                                return;
                            }
                        }
                    }

                    if (shouldFallbackToNextModel) {
                        if (!isolateState && modelManager != null) {
                            modelManager.markModelUnavailable(currentModel, modelFailureReason);
                        }

                        // Check remaining deadline before falling back to next model!
                        if (deadlineEpochMs - System.currentTimeMillis() < MIN_ATTEMPT_REMAINING_MS) {
                            Log.w(TAG, "[Gemini] Deadline exceeded before model fallback. Terminating.");
                            postError(callback, "AIからの応答に時間がかかっています（タイムアウト）。通信環境を確認のうえ再送してください。", terminalCalled);
                            return;
                        }

                        String nextModel = null;
                        for (String m : candidateModels) {
                            if (!triedModels.contains(m)) {
                                nextModel = m;
                                break;
                            }
                        }

                        if (nextModel != null) {
                            Log.i(TAG, String.format("[GeminiModel] fallback from=%s to=%s (reason=%s)",
                                    currentModel, nextModel, modelFailureReason));
                            final String fromM = currentModel;
                            final String toM = nextModel;
                            final String r = modelFailureReason;
                            postCallback(() -> {
                                if (callback != null) {
                                    callback.onModelFallback(fromM, toM, r);
                                }
                            });
                            continue; // Proceed to next model in outer loop!
                        } else {
                            Log.e(TAG, "[GeminiModel] All candidate models and API keys exhausted!");
                            postError(callback, "すべてのGeminiモデルおよびAPIキーで利用制限・エラーが発生しました。しばらく待ってから再度お試しいただくか、新しいAPIキーを追加してください。", terminalCalled);
                            return;
                        }
                    }
                }

                postError(callback, "利用可能なGeminiモデルまたは有効なAPIキーがありません。設定を確認してください。", terminalCalled);

            } catch (Exception e) {
                Log.e(TAG, "[Gemini] Top-level uncaught exception in request pipeline (" + operationName + "): " + e.getMessage(), e);
                postError(callback, classifyExceptionMessage(e), terminalCalled);
            }
        });
    }

    /**
     * Backward-compatible delegation to executeWithModelFallbackAndKeyRotation.
     */
    private void executeWithRotation(String operationName,
                                     ContentCallable callable,
                                     GeminiCallback callback,
                                     long startTime,
                                     int estTokens,
                                     boolean hasRecipeContext,
                                     int historyCount) {
        executeWithModelFallbackAndKeyRotation(
                operationName,
                (client, rawKey, model) -> callable.call(client, rawKey),
                callback,
                startTime,
                estTokens,
                hasRecipeContext,
                historyCount
        );
    }

    /**
     * Executes generateContent with exponential backoff for transient server errors (HTTP 503 / 502 / 504).
     * Timeouts (SocketTimeoutException / 408) are NOT retried on the same key per Phase 1-C.
     */
    public GenerateContentResponse executeWithRetry(Client client,
                                                     String model,
                                                     List<Content> contents,
                                                     GenerateContentConfig config,
                                                     GeminiCallback callback) throws Exception {
        return executeWithRetry(client, model, contents, config, callback, System.currentTimeMillis() + REQUEST_GLOBAL_DEADLINE_MS);
    }

    public GenerateContentResponse executeWithRetry(Client client,
                                                     String model,
                                                     List<Content> contents,
                                                     GenerateContentConfig config,
                                                     GeminiCallback callback,
                                                     long deadlineEpochMs) throws Exception {

        for (int attempt = 1; attempt <= MAX_TRANSIENT_RETRIES + 1; attempt++) {
            long remainingMs = deadlineEpochMs - System.currentTimeMillis();
            if (remainingMs < MIN_ATTEMPT_REMAINING_MS) {
                throw new SocketTimeoutException("Request deadline exceeded (remaining budget: " + remainingMs + "ms)");
            }

            long attemptStart = System.currentTimeMillis();
            try {
                return client.models.generateContent(model, contents, config);
            } catch (Exception e) {
                long duration = System.currentTimeMillis() - attemptStart;
                int code = extractStatusCode(e);
                Throwable root = getRootCause(e);

                boolean isTimeout = isTimeoutException(e);
                boolean isTransientServer = (code == 503 || code == 502 || code == 504
                        || e instanceof ServerException || root instanceof ConnectException);

                // Phase 1-C: DO NOT retry long read timeout / SocketTimeout on same key!
                // Only 503 / transient server errors retain bounded retry on the same key.
                if (isTransientServer && !isTimeout && attempt <= MAX_TRANSIENT_RETRIES) {
                    long backoff = (long) (INITIAL_RETRY_DELAY_MS * Math.pow(2, attempt - 1));
                    long jitter = (long) (Math.random() * 500);
                    long delayMs = backoff + jitter;

                    long currentRemaining = deadlineEpochMs - System.currentTimeMillis();
                    if (currentRemaining < delayMs + MIN_ATTEMPT_REMAINING_MS) {
                        Log.w(TAG, String.format("[Gemini] Insufficient remaining deadline (%dms) for retry backoff (%dms). Skipping retry.",
                                currentRemaining, delayMs));
                        throw e;
                    }

                    Log.w(TAG, String.format("[Gemini] Transient error (%s / code=%d) after %dms. Retrying in %dms (Attempt %d/%d)",
                            root.getClass().getSimpleName(), code, duration, delayMs, attempt, MAX_TRANSIENT_RETRIES));

                    final int currentAttempt = attempt;
                    final long currentDelayMs = delayMs;
                    if (callback != null) {
                        postCallback(() -> callback.onRetry(currentAttempt, MAX_TRANSIENT_RETRIES, currentDelayMs));
                    }

                    try {
                        Thread.sleep(delayMs);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new InterruptedIOException("Retry sleep interrupted");
                    }
                    continue;
                }

                // If timeout, non-transient, or retries exhausted, rethrow out to rotation pipeline immediately
                throw e;
            }
        }
        return null;
    }

    /**
     * Compression request with automatic key rotation on 429.
     * State is isolated (isolateState=true) so compression failures never pollute foreground chat state.
     */
    public void compressConversation(ConversationMemory existingMemory,
                                     String historyToCompressText,
                                     CompressionCallback callback) {

        if (keyManager == null || !keyManager.hasValidKey()) {
            if (callback != null) callback.onError("API key not configured");
            return;
        }

        String compressionSystemInstruction =
                "あなたは会話コンテキストの圧縮・要約エキスパートです。\n" +
                "過去の対話履歴から、今後のトレーニング対話に必要な長期的な情報（ユーザーの目標、好み、重要方針、決定事項）を抽出し、指定のJSON形式で出力してください。\n\n" +
                "【ルール】\n" +
                "1. アプリ側で管理されている生データ（種目名やセット数などのレシピ生データ）を要約にコピーしないでください。会話から判明したユーザーの『目標』『好み』『重要方針』に集中してください。\n" +
                "2. 一時的な雑談は除外し、必要最小限の文字数で簡潔にまとめてください。\n" +
                "3. 出力は必ず以下のJSON形式（Markdownのコードブロックなし、プレーンなJSON）のみを出力してください。\n\n" +
                "{\n" +
                "  \"summary\": \"全体的なトレーニング方針や対話の要約（50〜100文字程度）\",\n" +
                "  \"preferences\": [\"好みの傾向1\", \"好みの傾向2\"],\n" +
                "  \"goals\": [\"目標1\", \"目標2\"],\n" +
                "  \"decisions\": [\"決定事項1\"]\n" +
                "}";

        StringBuilder userContent = new StringBuilder();
        if (existingMemory != null && !existingMemory.isEmpty()) {
            userContent.append("■ 既存の長期記憶:\n").append(existingMemory.toPromptContextText()).append("\n\n");
        }
        userContent.append("■ 今回圧縮対象の会話履歴:\n").append(historyToCompressText);

        Content promptContent = Content.builder()
                .role("user")
                .parts(Collections.singletonList(Part.fromText(userContent.toString())))
                .build();

        long startTime = System.currentTimeMillis();
        long deadlineEpochMs = startTime + REQUEST_GLOBAL_DEADLINE_MS;

        executeWithModelFallbackAndKeyRotation(
                "compression",
                (client, rawKey, model) -> executeWithRetry(
                        client,
                        model,
                        Collections.singletonList(promptContent),
                        buildConfigForModel(model, compressionSystemInstruction, true, null, true),
                        null,
                        deadlineEpochMs
                ),
                new GeminiCallback() {
                    @Override
                    public void onSuccess(String responseText) {
                        ConversationMemory parsedMemory = parseCompressionJson(responseText);
                        int origTokens = (int) (historyToCompressText.length() * 0.75);
                        int compTokens = (parsedMemory != null) ? (int) (parsedMemory.toPromptContextText().length() * 0.75) : 0;
                        if (callback != null) {
                            callback.onSuccess(parsedMemory, origTokens, compTokens);
                        }
                    }

                    @Override
                    public void onError(String errorMessage) {
                        if (callback != null) {
                            callback.onError(errorMessage);
                        }
                    }
                },
                startTime,
                (int) (historyToCompressText.length() * 0.75),
                false,
                1,
                true // isolateState = true (background compression isolated!)
        );
    }

    /**
     * Backward-compatible overload for compressConversation.
     */
    public void compressConversation(String apiKey,
                                     ConversationMemory existingMemory,
                                     String historyToCompressText,
                                     CompressionCallback callback) {
        compressConversation(existingMemory, historyToCompressText, callback);
    }

    public void compressConversation(String apiKey,
                                     String historyToCompressText,
                                     ConversationMemory existingMemory,
                                     CompressionCallback callback) {
        compressConversation(existingMemory, historyToCompressText, callback);
    }

    /**
     * Accurately determines if an exception indicates 429, RESOURCE_EXHAUSTED, or Quota Exhaustion.
     * Guarantees that 400, 401, 403, 404, or network disconnections are NEVER misclassified as rotatable.
     */
    public static boolean isRateLimitOrQuotaExhausted(Throwable e) {
        if (e == null) return false;

        if (e instanceof ApiException) {
            ApiException apiEx = (ApiException) e;
            if (apiEx.code() == 429) return true;
            String status = apiEx.status();
            if (status != null && status.equalsIgnoreCase("RESOURCE_EXHAUSTED")) return true;
            String msg = apiEx.message();
            if (msg != null) {
                String lower = msg.toLowerCase();
                if (lower.contains("resource_exhausted") || lower.contains("quota exceeded")
                        || lower.contains("rate limit") || lower.contains("too many requests")) {
                    return true;
                }
            }
        }

        int code = extractStatusCode(e);
        if (code == 429) return true;

        Throwable root = getRootCause(e);
        if (root != null && root != e) {
            if (root instanceof ApiException) {
                return isRateLimitOrQuotaExhausted(root);
            }
            String rootMsg = root.getMessage();
            if (rootMsg != null) {
                String lower = rootMsg.toLowerCase();
                if (lower.contains("429") || lower.contains("resource_exhausted")
                        || lower.contains("quota exceeded") || lower.contains("rate limit")
                        || lower.contains("too many requests")) {
                    return true;
                }
            }
        }

        String msg = e.getMessage();
        if (msg != null) {
            String lower = msg.toLowerCase();
            if (lower.contains("429") || lower.contains("resource_exhausted")
                    || lower.contains("quota exceeded") || lower.contains("rate limit")
                    || lower.contains("too many requests")) {
                return true;
            }
        }

        return false;
    }

    private static List<Content> buildContentList(List<ChatMessage> history, String newUserMessage) {
        List<Content> contents = new ArrayList<>();

        if (history != null && !history.isEmpty()) {
            int historyEndIndex = history.size() - 1;
            ChatMessage lastMsg = history.get(historyEndIndex);
            if (lastMsg != null && lastMsg.getSender() == ChatMessage.Sender.USER
                    && newUserMessage != null && newUserMessage.trim().equals(ConversationContextManager.extractCleanContextText(lastMsg).trim())) {
                historyEndIndex--;
            }

            String lastRole = null;
            for (int i = 0; i <= historyEndIndex; i++) {
                ChatMessage msg = history.get(i);
                if (msg == null || msg.isError() || msg.getSender() == ChatMessage.Sender.SYSTEM) continue;

                String text = ConversationContextManager.extractCleanContextText(msg);
                if (text.isEmpty()) continue;

                String role = (msg.getSender() == ChatMessage.Sender.USER) ? "user" : "model";

                if (contents.isEmpty() && !"user".equals(role)) {
                    continue;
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

    private static Throwable getRootCause(Throwable t) {
        if (t == null) return new Exception("Unknown");
        Throwable cause = t;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause;
    }

    private static int extractStatusCode(Throwable e) {
        if (e == null) return 0;
        if (e instanceof ApiException) {
            return ((ApiException) e).code();
        }
        if (e instanceof SocketTimeoutException) return 408;

        String msg = e.getMessage();
        if (msg != null) {
            if (msg.contains("400")) return 400;
            if (msg.contains("401")) return 401;
            if (msg.contains("403")) return 403;
            if (msg.contains("404")) return 404;
            if (msg.contains("429")) return 429;
            if (msg.contains("500")) return 500;
            if (msg.contains("503")) return 503;
            if (msg.contains("502")) return 502;
            if (msg.contains("504")) return 504;
        }
        if (e.getCause() != null && e.getCause() != e) {
            return extractStatusCode(e.getCause());
        }
        return 0;
    }

    private static String classifyExceptionMessage(Throwable e) {
        if (e == null) return "Gemini API通信エラーが発生しました。";

        Throwable root = getRootCause(e);

        if (root instanceof UnknownHostException || e instanceof UnknownHostException) {
            return "インターネットに接続できませんでした（ホスト名の解決に失敗しました）。通信環境を確認してください。";
        }
        if (root instanceof ConnectException || e instanceof ConnectException) {
            return "Geminiサーバーへの接続に失敗しました。ネットワーク接続を確認してください。";
        }
        if (root instanceof SSLException || e instanceof SSLException) {
            return "安全な通信（SSL/TLS）の確立に失敗しました。端末の日時設定やネットワーク環境を確認してください。";
        }
        if (root instanceof SocketTimeoutException
                || (root instanceof InterruptedIOException && root.getMessage() != null && root.getMessage().toLowerCase().contains("timeout"))
                || (e.getMessage() != null && e.getMessage().toLowerCase().contains("timeout"))) {
            return "AIからの応答に時間がかかっています（タイムアウト）。通信環境を確認のうえ再送してください。";
        }
        if (root instanceof CancellationException || (root.getMessage() != null && root.getMessage().equalsIgnoreCase("Canceled"))) {
            return "リクエストがキャンセルされました。";
        }
        if (root instanceof OutOfMemoryError || e instanceof OutOfMemoryError) {
            return "端末のメモリが不足しています。アプリを再起動してください。";
        }

        int code = 0;
        if (e instanceof ApiException) {
            ApiException apiEx = (ApiException) e;
            code = apiEx.code();
        } else {
            code = extractStatusCode(e);
        }

        switch (code) {
            case 400:
                return "Geminiへのリクエスト形式が不正です (HTTP 400)。";
            case 401:
                return "Gemini APIの認証に失敗しました (HTTP 401)。APIキーを確認してください。";
            case 403:
                return "Gemini APIへのアクセス権限がありません (HTTP 403)。APIキーの権限を確認してください。";
            case 404:
                return "指定されたGeminiモデルまたはエンドポイントが見つかりません (HTTP 404)。";
            case 429:
                return "Gemini APIの利用制限（レートリミット）に達しました。しばらく待ってから再送してください (HTTP 429)。";
            case 500:
                return "Geminiサーバー内部エラーが発生しました (HTTP 500)。しばらくしてからお試しください。";
            case 502:
            case 503:
            case 504:
                return "Geminiサーバーが一時的に混雑しています (HTTP " + code + ")。しばらくしてからもう一度お試しください。";
            default:
                if (e instanceof GenAiIOException) {
                    return "通信エラーが発生しました: " + root.getMessage();
                }
                String msg = (e.getMessage() != null) ? e.getMessage() : "";
                return "Gemini APIエラー: " + msg;
        }
    }

    private ConversationMemory parseCompressionJson(String text) {
        if (text == null || text.trim().isEmpty()) return null;
        try {
            String clean = text.trim();
            if (clean.startsWith("```json")) {
                clean = clean.substring(7);
            } else if (clean.startsWith("```")) {
                clean = clean.substring(3);
            }
            if (clean.endsWith("```")) {
                clean = clean.substring(0, clean.length() - 3);
            }
            clean = clean.trim();

            JSONObject obj = new JSONObject(clean);
            String summary = obj.optString("summary", "");
            List<String> prefs = jsonArrayToList(obj.optJSONArray("preferences"));
            List<String> goals = jsonArrayToList(obj.optJSONArray("goals"));
            List<String> decisions = jsonArrayToList(obj.optJSONArray("decisions"));

            return new ConversationMemory(summary, prefs, goals, decisions);
        } catch (Exception e) {
            Log.w(TAG, "Failed to parse compression JSON response: " + e.getMessage());
            return new ConversationMemory(text.trim(), Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
        }
    }

    private List<String> jsonArrayToList(JSONArray arr) {
        if (arr == null) return Collections.emptyList();
        List<String> list = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            String s = arr.optString(i, null);
            if (s != null && !s.trim().isEmpty()) {
                list.add(s.trim());
            }
        }
        return list;
    }

    public static boolean isTimeoutException(Throwable e) {
        if (e == null) return false;
        Throwable root = getRootCause(e);
        if (root instanceof SocketTimeoutException) return true;
        if (root instanceof InterruptedIOException && root.getMessage() != null && root.getMessage().toLowerCase().contains("timeout")) return true;
        if (e.getMessage() != null && e.getMessage().toLowerCase().contains("timeout")) return true;
        int code = extractStatusCode(e);
        return code == 408;
    }

    public static boolean isTransientServerError(Throwable e) {
        if (e == null) return false;
        int code = extractStatusCode(e);
        Throwable root = getRootCause(e);
        return (code == 503 || code == 502 || code == 504
                || e instanceof ServerException || root instanceof ConnectException);
    }

    public void postSuccess(GeminiCallback callback, String text) {
        postSuccess(callback, text, null);
    }

    public void postSuccess(GeminiCallback callback, String text, AtomicBoolean terminalCalled) {
        if (terminalCalled != null && !terminalCalled.compareAndSet(false, true)) {
            return;
        }
        if (callback != null) {
            postCallback(() -> callback.onSuccess(text));
        }
    }

    public void postError(GeminiCallback callback, String errorMsg) {
        postError(callback, errorMsg, null);
    }

    public void postError(GeminiCallback callback, String errorMsg, AtomicBoolean terminalCalled) {
        if (terminalCalled != null && !terminalCalled.compareAndSet(false, true)) {
            return;
        }
        if (callback != null) {
            postCallback(() -> callback.onError(errorMsg));
        }
    }
}
