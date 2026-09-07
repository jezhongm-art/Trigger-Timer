package com.example.trigger_timer.ai;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.example.trigger_timer.ai.model.ConversationMemory;
import com.google.genai.Client;
import com.google.genai.errors.ApiException;
import com.google.genai.errors.ClientException;
import com.google.genai.errors.GenAiIOException;
import com.google.genai.errors.ServerException;
import com.google.genai.types.ClientOptions;
import com.google.genai.types.Content;
import com.google.genai.types.GenerateContentConfig;
import com.google.genai.types.GenerateContentResponse;
import com.google.genai.types.HttpOptions;
import com.google.genai.types.Part;
import com.google.genai.types.ThinkingConfig;

import org.json.JSONObject;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLException;

import okhttp3.OkHttpClient;

/**
 * Modern async client for Google Gemini API powered by the official Google GenAI SDK (`com.google.genai:google-genai`).
 * Targeted to `gemini-3.8-flash`.
 *
 * Conforms strictly to Gemini 3.8 Flash specifications:
 * - Uses `thinking_level` ("low") for responsive conversational reasoning.
 * - Removes deprecated parameters: temperature, top_p, top_k, candidate_count, thinking_budget.
 * - Sets millisecond-based timeout correctly to prevent premature socket cancellation.
 * - Injects custom OkHttpClient with robust connect/read/write/call timeouts.
 * - Accurately classifies exceptions into granular user-facing errors (never masking as generic network error).
 * - Centralizes retry logic for transient errors (HTTP 503 / timeout) without redundant loops.
 */
public class GeminiClient {
    private static final String TAG = "GeminiClient";

    public static final String GEMINI_MODEL = "gemini-3.8-flash";

    private static final int MAX_TRANSIENT_RETRIES = 1;
    private static final long INITIAL_RETRY_DELAY_MS = 1500L;
    private static final int TIMEOUT_MILLIS = 60_000; // 60 seconds in milliseconds

    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private Client genAiClient;
    private String currentApiKey;

    public interface GeminiCallback {
        void onSuccess(String responseText);
        void onError(String errorMessage);
        default void onRetry(int attempt, int maxRetries, long delayMs) {}
    }

    public interface TestConnectionCallback {
        void onSuccess(String message);
        void onError(int httpStatusCode, String message);
    }

    public interface CompressionCallback {
        void onSuccess(ConversationMemory compressedMemory, int originalTokens, int compressedTokens);
        void onError(String errorMessage);
    }

    public GeminiClient() {
    }

    /**
     * Obtains or recreates the Google GenAI SDK Client instance when the API key changes.
     * Configures custom OkHttpClient with appropriate network timeouts.
     */
    private synchronized Client getOrInitClient(String apiKey) {
        if (apiKey == null || apiKey.trim().isEmpty()) {
            return null;
        }
        String cleanKey = apiKey.trim();
        if (genAiClient == null || !cleanKey.equals(currentApiKey)) {
            Log.d(TAG, "Initializing Google GenAI SDK Client with updated API key.");
            this.currentApiKey = cleanKey;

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

            this.genAiClient = Client.builder()
                    .apiKey(cleanKey)
                    .httpOptions(httpOptions)
                    .clientOptions(clientOptions)
                    .build();
        }
        return genAiClient;
    }

    /**
     * Executes a minimal connection test to verify API key, model, and connectivity.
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
            try {
                Client client = getOrInitClient(apiKey);
                if (client == null) {
                    if (callback != null) {
                        mainHandler.post(() -> callback.onError(0, "Clientの初期化に失敗しました。"));
                    }
                    return;
                }

                Log.i(TAG, "[Gemini] test_connection_start: model=" + GEMINI_MODEL);

                GenerateContentConfig config = GenerateContentConfig.builder()
                        .thinkingConfig(ThinkingConfig.builder().thinkingLevel("low").build())
                        .build();

                GenerateContentResponse response = client.models.generateContent(
                        GEMINI_MODEL,
                        "Hello",
                        config
                );

                long durationMs = System.currentTimeMillis() - startTime;
                if (response != null && response.text() != null) {
                    Log.i(TAG, "[Gemini] test_connection_success: elapsedMs=" + durationMs);
                    if (callback != null) {
                        mainHandler.post(() -> callback.onSuccess("Gemini 3.8 Flash への接続に成功しました（正常）"));
                    }
                } else {
                    Log.w(TAG, "[Gemini] test_connection_empty: elapsedMs=" + durationMs);
                    if (callback != null) {
                        mainHandler.post(() -> callback.onError(0, "Geminiから空のレスポンスを受信しました。"));
                    }
                }
            } catch (Exception e) {
                long durationMs = System.currentTimeMillis() - startTime;
                int code = extractStatusCode(e);
                String msg = classifyExceptionMessage(e);
                Throwable root = getRootCause(e);
                Log.e(TAG, String.format("[Gemini] test_connection_failure: exception=%s, message=%s, rootCause=%s, elapsedMs=%d, statusCode=%d",
                        e.getClass().getSimpleName(), e.getMessage(), root.getClass().getSimpleName(), durationMs, code), e);
                if (callback != null) {
                    mainHandler.post(() -> callback.onError(code, msg));
                }
            }
        });
    }

    /**
     * Sends a normal conversational chat request to Gemini 3.8 Flash (plain text response).
     */
    public void generateChatContent(String apiKey,
                                    String systemInstruction,
                                    List<ChatMessage> conversationHistory,
                                    String newUserMessage,
                                    GeminiCallback callback) {

        if (apiKey == null || apiKey.trim().isEmpty()) {
            postError(callback, "Gemini APIキーが設定されていません。設定画面からAPIキーを入力してください。");
            return;
        }

        executor.execute(() -> {
            long startTime = System.currentTimeMillis();
            List<Content> contents = null;
            try {
                Client client = getOrInitClient(apiKey);
                if (client == null) {
                    postError(callback, "Gemini Clientの初期化に失敗しました。");
                    return;
                }

                contents = buildContentList(conversationHistory, newUserMessage);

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

                Log.i(TAG, String.format(
                        "[Gemini] request_start: model=%s, historyCount=%d, contextTokensEst=%d, hasRecipeContext=%b, chatApiCalls=1",
                        GEMINI_MODEL, contents.size(), estTokens, hasRecipe));

                GenerateContentResponse response = executeWithRetry(client, GEMINI_MODEL, contents, config, callback);
                long durationMs = System.currentTimeMillis() - startTime;

                if (response != null && response.text() != null && !response.text().trim().isEmpty()) {
                    String aiText = response.text().trim();
                    Log.i(TAG, String.format("[Gemini] response_success: elapsedMs=%d, responseLength=%d",
                            durationMs, aiText.length()));
                    postSuccess(callback, aiText);
                } else {
                    Log.w(TAG, String.format("[Gemini] request_empty_response: elapsedMs=%d", durationMs));
                    postError(callback, "AIの応答を処理できませんでした（空の応答）。");
                }

            } catch (Exception e) {
                long durationMs = System.currentTimeMillis() - startTime;
                int code = extractStatusCode(e);
                Throwable root = getRootCause(e);
                int count = (contents != null) ? contents.size() : 0;
                Log.e(TAG, String.format(
                        "[Gemini] request_failure: exception=%s, message=%s, rootCause=%s (%s), elapsedMs=%d, statusCode=%d, historyCount=%d",
                        e.getClass().getSimpleName(), e.getMessage(), root.getClass().getSimpleName(), root.getMessage(), durationMs, code, count), e);
                postError(callback, classifyExceptionMessage(e));
            }
        });
    }

    /**
     * Sends a recipe generation request to Gemini 3.8 Flash using Structured Output JSON.
     */
    public void generateRecipeContent(String apiKey,
                                      String recipeSystemInstruction,
                                      List<ChatMessage> conversationHistory,
                                      String newUserMessage,
                                      GeminiCallback callback) {

        if (apiKey == null || apiKey.trim().isEmpty()) {
            postError(callback, "Gemini APIキーが設定されていません。設定画面からAPIキーを入力してください。");
            return;
        }

        executor.execute(() -> {
            long startTime = System.currentTimeMillis();
            List<Content> contents = null;
            try {
                Client client = getOrInitClient(apiKey);
                if (client == null) {
                    postError(callback, "Gemini Clientの初期化に失敗しました。");
                    return;
                }

                contents = buildContentList(conversationHistory, newUserMessage);

                GenerateContentConfig.Builder configBuilder = GenerateContentConfig.builder()
                        .responseMimeType("application/json")
                        .thinkingConfig(ThinkingConfig.builder().thinkingLevel("low").build());

                if (recipeSystemInstruction != null && !recipeSystemInstruction.trim().isEmpty()) {
                    configBuilder.systemInstruction(
                            Content.fromParts(Part.fromText(recipeSystemInstruction.trim()))
                    );
                }

                GenerateContentConfig config = configBuilder.build();

                int estTokens = ConversationCompressionManager.estimateTokens(recipeSystemInstruction, conversationHistory, newUserMessage);
                Log.i(TAG, String.format(
                        "[Gemini] recipe_request_start: model=%s, historyCount=%d, contextTokensEst=%d",
                        GEMINI_MODEL, contents.size(), estTokens));

                GenerateContentResponse response = executeWithRetry(client, GEMINI_MODEL, contents, config, callback);
                long durationMs = System.currentTimeMillis() - startTime;

                if (response != null && response.text() != null && !response.text().trim().isEmpty()) {
                    String jsonText = response.text().trim();
                    Log.i(TAG, String.format("[Gemini] recipe_response_success: elapsedMs=%d, responseLength=%d",
                            durationMs, jsonText.length()));
                    postSuccess(callback, jsonText);
                } else {
                    Log.w(TAG, String.format("[Gemini] recipe_empty_response: elapsedMs=%d", durationMs));
                    postError(callback, "レシピの自動生成に失敗しました（空のレスポンス）。");
                }

            } catch (Exception e) {
                long durationMs = System.currentTimeMillis() - startTime;
                int code = extractStatusCode(e);
                Throwable root = getRootCause(e);
                int count = (contents != null) ? contents.size() : 0;
                Log.e(TAG, String.format(
                        "[Gemini] recipe_request_failure: exception=%s, message=%s, rootCause=%s (%s), elapsedMs=%d, statusCode=%d, historyCount=%d",
                        e.getClass().getSimpleName(), e.getMessage(), root.getClass().getSimpleName(), root.getMessage(), durationMs, code, count), e);
                postError(callback, classifyExceptionMessage(e));
            }
        });
    }

    /**
     * Executes a conversation compression request to summarize older conversations into long-term memory.
     */
    public void compressConversation(String apiKey,
                                     String historyToCompressText,
                                     ConversationMemory existingMemory,
                                     CompressionCallback callback) {

        if (apiKey == null || apiKey.trim().isEmpty()) {
            if (callback != null) callback.onError("API key not set");
            return;
        }

        executor.execute(() -> {
            long startTime = System.currentTimeMillis();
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

            try {
                Client client = getOrInitClient(apiKey);
                if (client == null) {
                    if (callback != null) callback.onError("Client initialization failed");
                    return;
                }

                Content promptContent = Content.builder()
                        .role("user")
                        .parts(Collections.singletonList(Part.fromText(userContent.toString())))
                        .build();

                GenerateContentConfig config = GenerateContentConfig.builder()
                        .responseMimeType("application/json")
                        .systemInstruction(Content.fromParts(Part.fromText(compressionSystemInstruction)))
                        .thinkingConfig(ThinkingConfig.builder().thinkingLevel("low").build())
                        .build();

                Log.i(TAG, "[Gemini] compression_request_start: origLength=" + historyToCompressText.length());

                GenerateContentResponse response = executeWithRetry(
                        client,
                        GEMINI_MODEL,
                        Collections.singletonList(promptContent),
                        config,
                        null
                );

                long durationMs = System.currentTimeMillis() - startTime;

                if (response != null && response.text() != null) {
                    String aiText = response.text().trim();
                    ConversationMemory parsedMemory = parseCompressionJson(aiText);

                    int origTokens = (int) (historyToCompressText.length() * 1.25);
                    int compTokens = (int) (parsedMemory.toPromptContextText().length() * 1.25);
                    Log.i(TAG, String.format("[Gemini] compression_success: elapsedMs=%d, origTokens~%d, compTokens~%d",
                            durationMs, origTokens, compTokens));

                    if (callback != null) {
                        mainHandler.post(() -> callback.onSuccess(parsedMemory, origTokens, compTokens));
                    }
                } else {
                    Log.w(TAG, "[Gemini] compression_empty_response: elapsedMs=" + durationMs);
                    if (callback != null) {
                        mainHandler.post(() -> callback.onError("Compression response was empty"));
                    }
                }

            } catch (Exception e) {
                long durationMs = System.currentTimeMillis() - startTime;
                Log.e(TAG, "[Gemini] compression_failure: elapsedMs=" + durationMs + ", " + e.getMessage(), e);
                if (callback != null) {
                    mainHandler.post(() -> callback.onError(classifyExceptionMessage(e)));
                }
            }
        });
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

                // If non-transient or retries exhausted, throw out
                throw e;
            }
        }
        return null;
    }

    /**
     * Builds typed Content list ensuring strict role alternation rules and user-first turn.
     */
    private List<Content> buildContentList(List<ChatMessage> conversationHistory, String newUserMessage) {
        List<Content> contents = new ArrayList<>();
        String lastRole = null;
        boolean hasFirstUserTurn = false;

        // 1. Add valid historical turns (must start with user turn)
        if (conversationHistory != null) {
            for (int i = 0; i < conversationHistory.size(); i++) {
                ChatMessage msg = conversationHistory.get(i);
                if (msg == null || msg.isError() || msg.getSender() == ChatMessage.Sender.SYSTEM) {
                    continue;
                }

                String text = msg.getText() != null ? msg.getText().trim() : "";
                if (text.isEmpty()) continue;

                String role = (msg.getSender() == ChatMessage.Sender.USER) ? "user" : "model";

                // Gemini API constraint: The first content turn MUST be "user"
                if (!hasFirstUserTurn) {
                    if (!"user".equals(role)) {
                        continue; // Skip leading model turns (e.g. initial welcome message)
                    }
                    hasFirstUserTurn = true;
                }

                // Strict turn alternation: role must alternate
                if (role.equals(lastRole)) {
                    continue;
                }

                Content turn = Content.builder()
                        .role(role)
                        .parts(Collections.singletonList(Part.fromText(text)))
                        .build();
                contents.add(turn);
                lastRole = role;
            }
        }

        // 2. Ensure current user message is appended as the latest user turn
        if (newUserMessage != null && !newUserMessage.trim().isEmpty()) {
            String trimmedNewMsg = newUserMessage.trim();
            if ("user".equals(lastRole) && !contents.isEmpty()) {
                // If previous turn was user (e.g. retry), update the last turn with the latest message
                Content updatedTurn = Content.builder()
                        .role("user")
                        .parts(Collections.singletonList(Part.fromText(trimmedNewMsg)))
                        .build();
                contents.set(contents.size() - 1, updatedTurn);
            } else {
                Content userTurn = Content.builder()
                        .role("user")
                        .parts(Collections.singletonList(Part.fromText(trimmedNewMsg)))
                        .build();
                contents.add(userTurn);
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

    /**
     * Unwraps nested exceptions down to the root cause.
     */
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

    /**
     * Accurately classifies exceptions into specific user-friendly error messages.
     * Differentiates network connection, timeout, authentication, rate limit, and API error formats.
     */
    private static String classifyExceptionMessage(Throwable e) {
        if (e == null) return "Gemini API通信エラーが発生しました。";

        Throwable root = getRootCause(e);

        // 1. Check for specific network/transport failures first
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

        // 2. Check for ApiException (Google GenAI SDK structured errors)
        int code = 0;
        String status = "";
        if (e instanceof ApiException) {
            ApiException apiEx = (ApiException) e;
            code = apiEx.code();
            status = (apiEx.status() != null) ? apiEx.status() : "";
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
        if (text == null) return new ConversationMemory();
        try {
            String cleanJson = text.trim();
            if (cleanJson.startsWith("```json")) {
                cleanJson = cleanJson.substring(7);
            } else if (cleanJson.startsWith("```")) {
                cleanJson = cleanJson.substring(3);
            }
            if (cleanJson.endsWith("```")) {
                cleanJson = cleanJson.substring(0, cleanJson.length() - 3);
            }
            cleanJson = cleanJson.trim();

            JSONObject obj = new JSONObject(cleanJson);
            return ConversationMemory.fromJsonObject(obj);
        } catch (Exception e) {
            Log.w(TAG, "Failed to parse structured JSON from compression output", e);
            ConversationMemory fallback = new ConversationMemory();
            fallback.setSummary(text.trim());
            return fallback;
        }
    }

    private void postSuccess(GeminiCallback callback, String text) {
        if (callback == null) return;
        mainHandler.post(() -> callback.onSuccess(text));
    }

    private void postError(GeminiCallback callback, String error) {
        if (callback == null) return;
        mainHandler.post(() -> callback.onError(error));
    }
}
