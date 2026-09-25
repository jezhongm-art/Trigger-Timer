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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLException;

import okhttp3.OkHttpClient;

/**
 * Robust Gemini 3.6 Flash Client with Google GenAI SDK:
 * - Supports 5-tier fallback hierarchy: 3.6 -> 3.8 -> 3.7 -> 3.5 -> 2.5
 * - Integrates with thread-safe multi-key auto-rotation on 429 / Quota Exhaustion
 * - Prioritizes key rotation within the same model to preserve Gemini 3.6 Flash
 * - Falls back to lower models only when the current model cannot be used across all keys
 * - Restores Gemini 3.6 Flash on next requests once temporary cooldown expires
 */
public class GeminiClient {
    private static final String TAG = "GeminiClient";

    public static final String GEMINI_MODEL = GeminiModelManager.PRIMARY_MODEL;

    private static final int MAX_TRANSIENT_RETRIES = 1;
    private static final long INITIAL_RETRY_DELAY_MS = 1500L;
    private static final int TIMEOUT_MILLIS = 60_000; // 60 seconds in milliseconds

    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Map<String, Client> clientCache = new ConcurrentHashMap<>();

    private GeminiKeyManager keyManager;
    private GeminiModelManager modelManager = GeminiModelManager.getInstance();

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
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .readTimeout(60, TimeUnit.SECONDS)
                    .writeTimeout(15, TimeUnit.SECONDS)
                    .callTimeout(70, TimeUnit.SECONDS)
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

        executor.execute(() -> {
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

                    GenerateContentConfig config = GenerateContentConfig.builder()
                            .thinkingConfig(ThinkingConfig.builder().thinkingLevel("low").build())
                            .build();

                    GenerateContentResponse response = client.models.generateContent(
                            model,
                            "Hello",
                            config
                    );

                    long durationMs = System.currentTimeMillis() - startTime;
                    if (response != null && response.text() != null) {
                        Log.i(TAG, "[GeminiModel] test_connection_success: model=" + model + ", elapsedMs=" + durationMs);
                        if (callback != null) {
                            final String msg = GeminiModelManager.PRIMARY_MODEL.equals(model)
                                    ? "Gemini 3.6 Flash への接続に成功しました（正常）"
                                    : "Gemini 3.6 Flashが一時的に利用不可のため、Fallbackモデル（" + model + "）で接続確認しました。";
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
     * Sends a conversational chat request to Gemini with automatic key rotation and model fallback.
     */
    public void generateChatContent(String systemInstruction,
                                    List<ChatMessage> conversationHistory,
                                    String newUserMessage,
                                    GeminiCallback callback) {

        List<Content> contents = buildContentList(conversationHistory, newUserMessage);

        GenerateContentConfig.Builder configBuilder = GenerateContentConfig.builder()
                .thinkingConfig(ThinkingConfig.builder().thinkingLevel("low").build());

        if (systemInstruction != null && !systemInstruction.trim().isEmpty()) {
            configBuilder.systemInstruction(
                    Content.fromParts(Part.fromText(systemInstruction.trim()))
            );
        }

        GenerateContentConfig config = configBuilder.build();
        int estTokens = ConversationCompressionManager.estimateTokens(systemInstruction, conversationHistory, newUserMessage);
        boolean hasRecipe = (systemInstruction != null && systemInstruction.contains("参照中のトレーニングレシピ"));

        executeWithModelFallbackAndKeyRotation(
                "chat",
                (client, rawKey, model) -> executeWithRetry(client, model, contents, config, callback),
                callback,
                System.currentTimeMillis(),
                estTokens,
                hasRecipe,
                contents.size()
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
     * Sends a recipe generation request with Structured Output JSON, automatic key rotation and model fallback.
     */
    public void generateRecipeContent(String systemInstruction,
                                      List<ChatMessage> conversationHistory,
                                      String newUserMessage,
                                      GeminiCallback callback) {

        List<Content> contents = buildContentList(conversationHistory, newUserMessage);

        GenerateContentConfig.Builder configBuilder = GenerateContentConfig.builder()
                .responseMimeType("application/json")
                .thinkingConfig(ThinkingConfig.builder().thinkingLevel("low").build());

        if (systemInstruction != null && !systemInstruction.trim().isEmpty()) {
            configBuilder.systemInstruction(
                    Content.fromParts(Part.fromText(systemInstruction.trim()))
            );
        }

        GenerateContentConfig config = configBuilder.build();
        int estTokens = ConversationCompressionManager.estimateTokens(systemInstruction, conversationHistory, newUserMessage);

        executeWithModelFallbackAndKeyRotation(
                "recipe",
                (client, rawKey, model) -> executeWithRetry(client, model, contents, config, callback),
                callback,
                System.currentTimeMillis(),
                estTokens,
                true,
                contents.size()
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
     * Sends a natural language meal analysis request with Structured Output JSON,
     * automatic key rotation and model fallback.
     */
    public void generateMealAnalysisContent(String systemInstruction,
                                            List<ChatMessage> conversationHistory,
                                            String newUserMessage,
                                            GeminiCallback callback) {

        List<Content> contents = buildContentList(conversationHistory, newUserMessage);

        GenerateContentConfig.Builder configBuilder = GenerateContentConfig.builder()
                .responseMimeType("application/json")
                .thinkingConfig(ThinkingConfig.builder().thinkingLevel("low").build());

        if (systemInstruction != null && !systemInstruction.trim().isEmpty()) {
            configBuilder.systemInstruction(
                    Content.fromParts(Part.fromText(systemInstruction.trim()))
            );
        }

        GenerateContentConfig config = configBuilder.build();
        int estTokens = ConversationCompressionManager.estimateTokens(systemInstruction, conversationHistory, newUserMessage);

        executeWithModelFallbackAndKeyRotation(
                "meal_analysis",
                (client, rawKey, model) -> executeWithRetry(client, model, contents, config, callback),
                callback,
                System.currentTimeMillis(),
                estTokens,
                false,
                contents.size()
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

        if (imageBytes == null || imageBytes.length == 0) {
            postError(callback, "画像データが空です。写真を選択し直してください。");
            return;
        }

        String actualMime = (mimeType != null && !mimeType.trim().isEmpty()) ? mimeType.trim() : "image/jpeg";
        String prompt = GeminiPromptBuilder.buildFoodPhotoAnalysisPrompt(userPrompt);

        List<Content> contents = new ArrayList<>();
        contents.add(Content.fromParts(
                Part.fromBytes(imageBytes, actualMime),
                Part.fromText(prompt)
        ));

        GenerateContentConfig.Builder configBuilder = GenerateContentConfig.builder()
                .responseMimeType("application/json")
                .thinkingConfig(ThinkingConfig.builder().thinkingLevel("low").build());

        GenerateContentConfig config = configBuilder.build();
        int estTokens = 1500;

        executeWithModelFallbackAndKeyRotation(
                "food_photo_analysis",
                (client, rawKey, model) -> executeWithRetry(client, model, contents, config, callback),
                callback,
                System.currentTimeMillis(),
                estTokens,
                false,
                1
        );
    }

    /**
     * Core execution pipeline combining 5-tier linear model fallback with API key rotation:
     * 1. Iterates through candidate models (3.6 -> 3.8 -> 3.7 -> 3.5 -> 2.5).
     * 2. For each model, attempts all available enabled API keys in round-robin fashion.
     * 3. On 429: Rotates API keys on the SAME model first to preserve 3.6 / higher models.
     * 4. On 503 / Timeout: Executes transient retry on same key, then key rotation, and only falls back if all keys fail.
     * 5. On 404 Model Not Found: Directly transitions to next model.
     * 6. On Application bugs (400 Bad Request, NPE, etc.) or Network offline: Terminates immediately without fallback.
     * 7. Cooldown applied to failed models so subsequent requests temporarily skip them; reverts back to 3.6 when cooldown expires.
     */
    public void executeWithModelFallbackAndKeyRotation(String operationName,
                                                       ContentCallableWithModel callable,
                                                       GeminiCallback callback,
                                                       long startTime,
                                                       int estTokens,
                                                       boolean hasRecipeContext,
                                                       int historyCount) {

        if (keyManager == null || !keyManager.hasValidKey()) {
            postError(callback, "Gemini APIキーが設定されていません。設定画面からAPIキーを入力してください。");
            return;
        }

        executor.execute(() -> {
            List<String> candidateModels = (modelManager != null)
                    ? modelManager.getCandidateModels()
                    : Collections.singletonList(GEMINI_MODEL);

            int availableKeyCount = keyManager.getEnabledKeyCount();
            Set<String> triedModels = new HashSet<>();

            for (String currentModel : candidateModels) {
                triedModels.add(currentModel);
                Log.i(TAG, "[GeminiModel] request_start model=" + currentModel);

                Set<String> triedKeyIdsForThisModel = new HashSet<>();
                ApiKeyEntry currentKey = keyManager.getActiveKeyEntry();

                boolean shouldFallbackToNextModel = false;
                String modelFailureReason = null;

                while (currentKey != null && triedKeyIdsForThisModel.size() < availableKeyCount) {
                    triedKeyIdsForThisModel.add(currentKey.getId());
                    int keyIndex = keyManager.getKeyIndex(currentKey.getId());
                    String rawKey = keyManager.getOrDecryptKey(currentKey);

                    if (rawKey == null || rawKey.trim().isEmpty()) {
                        currentKey = keyManager.rotateToNextKey(currentKey.getId(), triedKeyIdsForThisModel);
                        continue;
                    }

                    Log.i(TAG, String.format(
                            "[GeminiKeyManager] requestStart activeKeyIndex=%d availableKeyCount=%d (model=%s, historyCount=%d, tokensEst=%d, recipe=%b, op=%s)",
                            keyIndex, availableKeyCount, currentModel, historyCount, estTokens, hasRecipeContext, operationName));

                    Client client = getOrInitClient(rawKey);
                    if (client == null) {
                        currentKey = keyManager.rotateToNextKey(currentKey.getId(), triedKeyIdsForThisModel);
                        continue;
                    }

                    try {
                        GenerateContentResponse response = callable.call(client, rawKey, currentModel);
                        long durationMs = System.currentTimeMillis() - startTime;

                        if (response != null && response.text() != null && !response.text().trim().isEmpty()) {
                            String aiText = response.text().trim();
                            keyManager.onKeySuccess(currentKey.getId());
                            if (modelManager != null) {
                                modelManager.onModelSuccess(currentModel);
                            }
                            Log.i(TAG, String.format(
                                    "[Gemini] response_success: elapsedMs=%d, responseLength=%d, keyIndex=%d, model=%s",
                                    durationMs, aiText.length(), keyIndex, currentModel));
                            postSuccess(callback, aiText);
                            return;
                        } else {
                            Log.w(TAG, String.format("[Gemini] request_empty_response: elapsedMs=%d, keyIndex=%d, model=%s",
                                    durationMs, keyIndex, currentModel));
                            postError(callback, "AIの応答を処理できませんでした（空の応答）。");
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
                            postError(callback, classifyExceptionMessage(e));
                            return;
                        }

                        // 2. Network Disconnected Check (NEVER fallback or rotate)
                        if (GeminiModelManager.isNetworkDisconnected(e)) {
                            Log.e(TAG, String.format("[Gemini] Network offline error detected (no fallback): %s (%s)",
                                    root.getClass().getSimpleName(), root.getMessage()), e);
                            postError(callback, classifyExceptionMessage(e));
                            return;
                        }

                        // 3. 429 Rate Limit / Quota Exhaustion Check -> Rotate API Key on SAME model!
                        if (isRateLimitOrQuotaExhausted(e)) {
                            long retryAfterMs = GeminiKeyManager.parseRetryAfterMs(e.getMessage());
                            keyManager.markRateLimited(currentKey.getId(), retryAfterMs);

                            ApiKeyEntry nextKey = keyManager.rotateToNextKey(currentKey.getId(), triedKeyIdsForThisModel);
                            if (nextKey != null) {
                                int nextIndex = keyManager.getKeyIndex(nextKey.getId());
                                Log.i(TAG, String.format(
                                        "[GeminiKeyManager] retry keyIndex=%d (rotated from=%d) on model=%s",
                                        nextIndex, keyIndex, currentModel));

                                final String oldName = currentKey.getName();
                                final String newName = nextKey.getName();
                                mainHandler.post(() -> {
                                    if (callback != null) {
                                        callback.onKeyRotated(oldName, newName, nextIndex, availableKeyCount);
                                    }
                                });

                                currentKey = nextKey;
                                continue; // Retry with next key on current model!
                            } else {
                                // All registered enabled keys exhausted on this model with 429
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

                        // 5. 503 / 502 / 504 / 408 / ServerException / Timeout (already tried transient retry in executeWithRetry)
                        boolean isTimeout = (root instanceof SocketTimeoutException)
                                || (root instanceof InterruptedIOException && root.getMessage() != null && root.getMessage().toLowerCase().contains("timeout"))
                                || (e.getMessage() != null && e.getMessage().toLowerCase().contains("timeout"))
                                || code == 408;

                        if (code == 503 || code == 502 || code == 504 || isTimeout || e instanceof ServerException) {
                            ApiKeyEntry nextKey = keyManager.rotateToNextKey(currentKey.getId(), triedKeyIdsForThisModel);
                            if (nextKey != null) {
                                int nextIndex = keyManager.getKeyIndex(nextKey.getId());
                                Log.i(TAG, String.format("[GeminiKeyManager] retry keyIndex=%d on server error for model=%s",
                                        nextIndex, currentModel));
                                currentKey = nextKey;
                                continue;
                            } else {
                                shouldFallbackToNextModel = true;
                                modelFailureReason = "サーバー混雑またはタイムアウト (HTTP " + code + ")";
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
                                postError(callback, classifyExceptionMessage(e));
                                return;
                            }
                        }

                        // 7. General Model Fallback Check
                        if (GeminiModelManager.isModelFallbackEligible(e)) {
                            shouldFallbackToNextModel = true;
                            modelFailureReason = e.getMessage();
                            break;
                        } else {
                            postError(callback, classifyExceptionMessage(e));
                            return;
                        }
                    }
                }

                if (shouldFallbackToNextModel) {
                    if (modelManager != null) {
                        modelManager.markModelUnavailable(currentModel, modelFailureReason);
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
                        mainHandler.post(() -> {
                            if (callback != null) {
                                callback.onModelFallback(fromM, toM, r);
                            }
                        });
                        continue; // Proceed to next model in outer loop!
                    } else {
                        Log.e(TAG, "[GeminiModel] All candidate models and API keys exhausted!");
                        postError(callback, "すべてのGeminiモデルおよびAPIキーで利用制限・エラーが発生しました。しばらく待ってから再度お試しいただくか、新しいAPIキーを追加してください。");
                        return;
                    }
                }
            }

            postError(callback, "利用可能なGeminiモデルまたは有効なAPIキーがありません。設定を確認してください。");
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
     * Executes generateContent with exponential backoff for transient server errors (HTTP 503 / 502 / 504 / timeout).
     */
    private GenerateContentResponse executeWithRetry(Client client,
                                                     String model,
                                                     List<Content> contents,
                                                     GenerateContentConfig config,
                                                     GeminiCallback callback) throws Exception {

        for (int attempt = 1; attempt <= MAX_TRANSIENT_RETRIES + 1; attempt++) {
            long attemptStart = System.currentTimeMillis();
            try {
                return client.models.generateContent(model, contents, config);
            } catch (Exception e) {
                long duration = System.currentTimeMillis() - attemptStart;
                int code = extractStatusCode(e);
                Throwable root = getRootCause(e);

                boolean isTimeout = (root instanceof SocketTimeoutException)
                        || (root instanceof InterruptedIOException && root.getMessage() != null && root.getMessage().toLowerCase().contains("timeout"))
                        || (e.getMessage() != null && e.getMessage().toLowerCase().contains("timeout"))
                        || code == 408;

                boolean isTransientServer = (code == 503 || code == 502 || code == 504
                        || e instanceof ServerException || root instanceof ConnectException);

                if ((isTransientServer || isTimeout) && attempt <= MAX_TRANSIENT_RETRIES) {
                    long backoff = (long) (INITIAL_RETRY_DELAY_MS * Math.pow(2, attempt - 1));
                    long jitter = (long) (Math.random() * 500);
                    long delayMs = backoff + jitter;

                    Log.w(TAG, String.format("[Gemini] Transient error (%s / code=%d) after %dms. Retrying in %dms (Attempt %d/%d)",
                            root.getClass().getSimpleName(), code, duration, delayMs, attempt, MAX_TRANSIENT_RETRIES));

                    final int currentAttempt = attempt;
                    final long currentDelayMs = delayMs;
                    if (callback != null) {
                        mainHandler.post(() -> callback.onRetry(currentAttempt, MAX_TRANSIENT_RETRIES, currentDelayMs));
                    }

                    Thread.sleep(delayMs);
                    continue;
                }

                // If non-transient or retries exhausted, rethrow out to rotation pipeline
                throw e;
            }
        }
        return null;
    }

    /**
     * Compression request with automatic key rotation on 429.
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

        GenerateContentConfig config = GenerateContentConfig.builder()
                .responseMimeType("application/json")
                .systemInstruction(Content.fromParts(Part.fromText(compressionSystemInstruction)))
                .thinkingConfig(ThinkingConfig.builder().thinkingLevel("low").build())
                .build();

        executeWithModelFallbackAndKeyRotation(
                "compression",
                (client, rawKey, model) -> client.models.generateContent(
                        model,
                        Collections.singletonList(promptContent),
                        config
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
                System.currentTimeMillis(),
                (int) (historyToCompressText.length() * 0.75),
                false,
                1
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

        if (history != null) {
            String lastRole = null;
            for (ChatMessage msg : history) {
                if (msg == null || msg.isError()) continue;

                String text = msg.getText();
                if (text == null || text.trim().isEmpty()) continue;

                String role = (msg.getSender() == ChatMessage.Sender.USER) ? "user" : "model";

                if (contents.isEmpty() && !"user".equals(role)) {
                    continue;
                }

                if (role.equals(lastRole)) {
                    Content prev = contents.get(contents.size() - 1);
                    List<Part> combinedParts = new ArrayList<>(prev.parts().orElse(Collections.emptyList()));
                    combinedParts.add(Part.fromText("\n" + text.trim()));
                    contents.set(contents.size() - 1, Content.builder().role(role).parts(combinedParts).build());
                } else {
                    contents.add(Content.builder()
                            .role(role)
                            .parts(Collections.singletonList(Part.fromText(text.trim())))
                            .build());
                    lastRole = role;
                }
            }
        }

        if (newUserMessage != null && !newUserMessage.trim().isEmpty()) {
            if (!contents.isEmpty() && "user".equals(contents.get(contents.size() - 1).role().orElse(""))) {
                Content prev = contents.get(contents.size() - 1);
                List<Part> combinedParts = new ArrayList<>(prev.parts().orElse(Collections.emptyList()));
                combinedParts.add(Part.fromText("\n" + newUserMessage.trim()));
                contents.set(contents.size() - 1, Content.builder().role("user").parts(combinedParts).build());
            } else {
                contents.add(Content.builder()
                        .role("user")
                        .parts(Collections.singletonList(Part.fromText(newUserMessage.trim())))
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

    private void postSuccess(GeminiCallback callback, String text) {
        if (callback != null) {
            mainHandler.post(() -> callback.onSuccess(text));
        }
    }

    private void postError(GeminiCallback callback, String errorMsg) {
        if (callback != null) {
            mainHandler.post(() -> callback.onError(errorMsg));
        }
    }
}
