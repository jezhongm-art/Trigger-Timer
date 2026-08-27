package com.example.trigger_timer.ai;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.example.trigger_timer.ai.api.GeminiApiService;
import com.example.trigger_timer.ai.api.RetrofitClientInstance;
import com.example.trigger_timer.ai.dto.Content;
import com.example.trigger_timer.ai.dto.GeminiApiRequest;
import com.example.trigger_timer.ai.dto.GeminiApiResponse;
import com.example.trigger_timer.ai.dto.GenerationConfig;
import com.example.trigger_timer.ai.dto.Part;
import com.example.trigger_timer.ai.dto.SystemInstruction;
import com.example.trigger_timer.ai.model.ConversationMemory;
import com.google.gson.JsonSyntaxException;

import org.json.JSONObject;

import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import retrofit2.Response;

/**
 * Modern async client for Google Gemini API (model `gemini-3.7-flash`) powered by Retrofit 2 + Gson + OkHttp.
 * Fully adheres to the official Gemini 3.7 Flash REST API schema.
 * Implements precise HTTP error code classification and robust JsonSyntaxException isolation.
 */
public class GeminiClient {
    private static final String TAG = "GeminiClient";

    public static final String GEMINI_MODEL = "gemini-3.7-flash";

    private static final int MAX_503_RETRIES = 2;
    private static final long INITIAL_RETRY_DELAY_MS = 1000L;

    private final GeminiApiService apiService;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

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
        this.apiService = RetrofitClientInstance.getApiService();
    }

    /**
     * Executes a minimal connection test via Retrofit to verify API key, model, and connectivity.
     */
    public void testConnection(String apiKey, TestConnectionCallback callback) {
        if (apiKey == null || apiKey.trim().isEmpty()) {
            if (callback != null) {
                mainHandler.post(() -> callback.onError(0, "APIキーが入力されていません。"));
            }
            return;
        }

        String cleanKey = apiKey.trim();
        executor.execute(() -> {
            try {
                GeminiApiRequest request = new GeminiApiRequest();
                request.addContent(new Content("user", "Hello"));
                request.setGenerationConfig(new GenerationConfig(null, 10, 0));

                Response<GeminiApiResponse> response = apiService.generateContent(cleanKey, request).execute();
                int responseCode = response.code();
                Log.d(TAG, "Test connection response code: " + responseCode);

                if (response.isSuccessful() && response.body() != null) {
                    if (callback != null) {
                        mainHandler.post(() -> callback.onSuccess("Gemini 3.7 Flash への接続に成功しました（正常）"));
                    }
                } else {
                    String errBody = (response.errorBody() != null) ? response.errorBody().string() : "";
                    Log.w(TAG, "Test connection failed (HTTP " + responseCode + "): " + errBody);
                    String errorMsg = classifyErrorMessage(responseCode, errBody);
                    if (callback != null) {
                        mainHandler.post(() -> callback.onError(responseCode, errorMsg));
                    }
                }
            } catch (SocketTimeoutException e) {
                if (callback != null) {
                    mainHandler.post(() -> callback.onError(408, "接続がタイムアウトしました。通信環境を確認してください。"));
                }
            } catch (JsonSyntaxException e) {
                Log.e(TAG, "Test connection JsonSyntaxException", e);
                if (callback != null) {
                    mainHandler.post(() -> callback.onError(0, "APIレスポンス形式が不正です (JSON解析エラー)。"));
                }
            } catch (Exception e) {
                Log.e(TAG, "Test connection exception", e);
                if (callback != null) {
                    mainHandler.post(() -> callback.onError(0, "接続エラー: " + e.getMessage()));
                }
            }
        });
    }

    /**
     * Executes a compression request via Retrofit to summarize older conversations.
     */
    public void compressConversation(String apiKey,
                                     String historyToCompressText,
                                     ConversationMemory existingMemory,
                                     CompressionCallback callback) {

        if (apiKey == null || apiKey.trim().isEmpty()) {
            if (callback != null) callback.onError("API key not set");
            return;
        }

        String cleanKey = apiKey.trim();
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
                GeminiApiRequest request = new GeminiApiRequest();
                request.setSystemInstruction(new SystemInstruction(compressionSystemInstruction));
                request.addContent(new Content("user", userContent.toString()));
                request.setGenerationConfig(new GenerationConfig(0.2, 800, 0));

                GeminiApiResponse apiResponse = executeRetrofitWithRetry(cleanKey, request, null);
                long durationMs = System.currentTimeMillis() - startTime;

                if (apiResponse != null) {
                    String aiText = apiResponse.getFirstCandidateText();
                    ConversationMemory parsedMemory = parseCompressionJson(aiText);

                    int origTokens = (int) (historyToCompressText.length() * 1.25);
                    int compTokens = (int) (parsedMemory.toPromptContextText().length() * 1.25);
                    Log.d(TAG, "Compression completed in " + durationMs + "ms: origTokens~" + origTokens + ", compTokens~" + compTokens);

                    if (callback != null) {
                        mainHandler.post(() -> callback.onSuccess(parsedMemory, origTokens, compTokens));
                    }
                } else {
                    if (callback != null) {
                        mainHandler.post(() -> callback.onError("Compression request failed"));
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "Compression execution error", e);
                if (callback != null) {
                    mainHandler.post(() -> callback.onError(e.getMessage()));
                }
            }
        });
    }

    /**
     * Sends a chat request to Gemini 3.7 Flash using Retrofit 2 + Gson with low thinking level for ultra-fast instant conversational responses.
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

        String cleanKey = apiKey.trim();
        executor.execute(() -> {
            long startTime = System.currentTimeMillis();
            try {
                GeminiApiRequest request = buildGenerateRequest(systemInstruction, conversationHistory, newUserMessage);
                request.setGenerationConfig(new GenerationConfig(0.3, 4096, 0));

                int historyCount = (conversationHistory != null) ? conversationHistory.size() : 0;
                int estTokens = ConversationCompressionManager.estimateTokens(systemInstruction, conversationHistory, newUserMessage);
                Log.d(TAG, "Gemini request started: model=" + GEMINI_MODEL + ", historyCount=" + historyCount + ", estimatedTokens=" + estTokens + ", thinkingLevel=low");

                GeminiApiResponse apiResponse = executeRetrofitWithRetry(cleanKey, request, callback);
                long durationMs = System.currentTimeMillis() - startTime;

                if (apiResponse != null) {
                    String aiText = apiResponse.getFirstCandidateText();
                    if (aiText != null && !aiText.trim().isEmpty()) {
                        Log.d(TAG, "Gemini response received in " + durationMs + "ms, length=" + aiText.length());
                        postSuccess(callback, aiText.trim());
                    } else {
                        Log.w(TAG, "Gemini empty candidate response in " + durationMs + "ms");
                        postError(callback, "Geminiから有効な回答が得られませんでした。");
                    }
                }
            } catch (JsonSyntaxException e) {
                long durationMs = System.currentTimeMillis() - startTime;
                Log.e(TAG, "Gemini JsonSyntaxException after " + durationMs + "ms", e);
                postError(callback, "Gemini APIレスポンスの形式が不正です (JSON解析エラー)。");
            } catch (Exception e) {
                long durationMs = System.currentTimeMillis() - startTime;
                Log.e(TAG, "Gemini generateChatContent error after " + durationMs + "ms", e);
                postError(callback, "リクエスト処理エラー: " + e.getMessage());
            }
        });
    }

    /**
     * Executes Retrofit call with exponential backoff on HTTP 503 (UNAVAILABLE).
     */
    private GeminiApiResponse executeRetrofitWithRetry(String apiKey, GeminiApiRequest request, GeminiCallback callback) throws Exception {
        for (int attempt = 1; attempt <= MAX_503_RETRIES + 1; attempt++) {
            long attemptStart = System.currentTimeMillis();
            try {
                Response<GeminiApiResponse> response = apiService.generateContent(apiKey.trim(), request).execute();
                int responseCode = response.code();
                long attemptDuration = System.currentTimeMillis() - attemptStart;
                Log.d(TAG, "Gemini 3.7 Flash Retrofit HTTP " + responseCode + " (Attempt " + attempt + ", " + attemptDuration + "ms)");

                if (response.isSuccessful() && response.body() != null) {
                    return response.body();
                }

                // Check for server overload (HTTP 503 UNAVAILABLE, 502, 504)
                boolean isOverloaded = (responseCode == 503 || responseCode == 502 || responseCode == 504 || responseCode == 408);
                if (isOverloaded && attempt <= MAX_503_RETRIES) {
                    long backoff = (long) (INITIAL_RETRY_DELAY_MS * Math.pow(2, attempt - 1));
                    long jitter = (long) (Math.random() * 500);
                    long delayMs = backoff + jitter;

                    Log.w(TAG, "Server transient error (" + responseCode + "). Retrying in " + delayMs + "ms (Attempt " + attempt + "/" + MAX_503_RETRIES + ")");

                    final int currentAttempt = attempt;
                    final long currentDelayMs = delayMs;
                    if (callback != null) {
                        mainHandler.post(() -> callback.onRetry(currentAttempt, MAX_503_RETRIES, currentDelayMs));
                    }

                    Thread.sleep(delayMs);
                    continue; // Retry
                }

                // Handle distinct client and server error codes
                String errBody = (response.errorBody() != null) ? response.errorBody().string() : "";
                Log.e(TAG, "Gemini API error (HTTP " + responseCode + "): " + errBody);

                String classifiedMessage = classifyErrorMessage(responseCode, errBody);
                postError(callback, classifiedMessage);
                return null;

            } catch (SocketTimeoutException e) {
                long duration = System.currentTimeMillis() - attemptStart;
                Log.w(TAG, "SocketTimeoutException after " + duration + "ms (Attempt " + attempt + ")");
                postError(callback, "Gemini APIへの接続がタイムアウトしました。通信環境を確認のうえ再送してください。");
                return null;
            } catch (JsonSyntaxException e) {
                long duration = System.currentTimeMillis() - attemptStart;
                Log.e(TAG, "JsonSyntaxException after " + duration + "ms (Attempt " + attempt + ")", e);
                postError(callback, "Gemini APIレスポンスの形式が不正です (JSON解析エラー)。");
                return null;
            } catch (java.io.IOException e) {
                long duration = System.currentTimeMillis() - attemptStart;
                Log.w(TAG, "IOException (" + e.getMessage() + ") after " + duration + "ms");
                postError(callback, "ネットワーク通信エラーが発生しました。インターネット接続を確認してください。");
                return null;
            }
        }
        return null;
    }

    /**
     * Accurately classifies HTTP status codes and error bodies into specific user error messages.
     */
    private static String classifyErrorMessage(int responseCode, String errBody) {
        switch (responseCode) {
            case 400:
                return "Geminiへのリクエスト形式が不正です (HTTP 400)。";
            case 401:
                return "Gemini APIキーが無効、または認証に失敗しました (HTTP 401)。APIキーを確認してください。";
            case 403:
                return "Gemini APIへのアクセス権限がありません (HTTP 403)。APIキーの権限を確認してください。";
            case 404:
                return "指定されたGeminiモデルまたはエンドポイントが見つかりません (HTTP 404)。";
            case 429:
                return "Gemini APIの利用制限（レートリミット）に達しました。しばらく待ってから再送してください (HTTP 429)。";
            case 500:
                return "Geminiサーバー内部エラーが発生しました (HTTP 500)。しばらくしてからお試しください。";
            case 503:
                return "Geminiサーバーが一時的に混雑しています (HTTP 503)。しばらくしてからもう一度お試しください。";
            default:
                return "Gemini API通信エラー (HTTP " + responseCode + ")。";
        }
    }

    /**
     * Builds typed GeminiApiRequest ensuring strict role alternation rules and user-first turn.
     */
    private GeminiApiRequest buildGenerateRequest(String systemInstruction,
                                                 List<ChatMessage> conversationHistory,
                                                 String newUserMessage) {
        GeminiApiRequest request = new GeminiApiRequest();

        if (systemInstruction != null && !systemInstruction.trim().isEmpty()) {
            request.setSystemInstructionText(systemInstruction.trim());
        }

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

                request.addContent(new Content(role, text));
                lastRole = role;
            }
        }

        // 2. Ensure current user message is appended as the latest user turn
        if (newUserMessage != null && !newUserMessage.trim().isEmpty()) {
            String trimmedNewMsg = newUserMessage.trim();
            if ("user".equals(lastRole) && !request.getContents().isEmpty()) {
                // If previous turn was user (e.g. retry), update the last turn with the latest message
                request.getContents().get(request.getContents().size() - 1).setParts(
                        java.util.Collections.singletonList(new Part(trimmedNewMsg))
                );
            } else {
                request.addContent(new Content("user", trimmedNewMsg));
            }
        }

        if (request.getContents().isEmpty()) {
            request.addContent(new Content("user", "こんにちは"));
        }

        return request;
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
