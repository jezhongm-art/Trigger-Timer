package com.example.trigger_timer.ai;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.example.trigger_timer.ai.model.ConversationMemory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Async client for Google Gemini API, fixed to model `gemini-3.7-flash`.
 * Fully adheres to the official Gemini 3.7 Flash REST API schema:
 * Uses `thinkingConfig: { "thinkingLevel": "low" }` for ultra-fast conversational responses.
 * Implements precise HTTP error code classification (400, 401, 403, 404, 429, 500, 503, Timeout).
 */
public class GeminiClient {
    private static final String TAG = "GeminiClient";

    // Centralized Model Identifier - Fixed to official gemini-3.7-flash
    public static final String GEMINI_MODEL = "gemini-3.7-flash";
    private static final String BASE_GENERATE_URL = "https://generativelanguage.googleapis.com/v1beta/models/" + GEMINI_MODEL + ":generateContent";

    // Network Timeouts & Retry Configuration
    private static final int CONNECT_TIMEOUT_MS = 15000; // 15 seconds
    private static final int READ_TIMEOUT_MS = 35000;    // 35 seconds
    private static final int MAX_503_RETRIES = 2;        // Up to 2 retries for transient 503/server overload
    private static final long INITIAL_RETRY_DELAY_MS = 1000L;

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

    /**
     * Executes a minimal connection test (sending a simple text) to verify the API key, model, and network connectivity.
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
            HttpURLConnection conn = null;
            try {
                URL url = new URL(BASE_GENERATE_URL + "?key=" + cleanKey);
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(15000);
                conn.setDoOutput(true);

                // Minimal request payload
                JSONObject rootJson = new JSONObject();
                JSONArray contents = new JSONArray();
                JSONObject msg = new JSONObject();
                msg.put("role", "user");
                JSONArray parts = new JSONArray();
                JSONObject part = new JSONObject();
                part.put("text", "Hello");
                parts.put(part);
                msg.put("parts", parts);
                contents.put(msg);
                rootJson.put("contents", contents);

                JSONObject genConfig = new JSONObject();
                genConfig.put("maxOutputTokens", 10);
                JSONObject thinkingConfig = new JSONObject();
                thinkingConfig.put("thinkingLevel", "low");
                genConfig.put("thinkingConfig", thinkingConfig);
                rootJson.put("generationConfig", genConfig);

                byte[] postData = rootJson.toString().getBytes(StandardCharsets.UTF_8);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(postData);
                    os.flush();
                }

                int responseCode = conn.getResponseCode();
                Log.d(TAG, "Test connection response code: " + responseCode);

                if (responseCode == HttpURLConnection.HTTP_OK) {
                    if (callback != null) {
                        mainHandler.post(() -> callback.onSuccess("Gemini 3.7 Flash への接続に成功しました（正常）"));
                    }
                } else {
                    String errBody = readStream(conn.getErrorStream());
                    Log.w(TAG, "Test connection failed (HTTP " + responseCode + "): " + errBody);
                    String errorMsg = classifyErrorMessage(responseCode, errBody);
                    if (callback != null) {
                        mainHandler.post(() -> callback.onError(responseCode, errorMsg));
                    }
                }
            } catch (java.net.SocketTimeoutException e) {
                if (callback != null) {
                    mainHandler.post(() -> callback.onError(408, "接続がタイムアウトしました。通信環境を確認してください。"));
                }
            } catch (Exception e) {
                Log.e(TAG, "Test connection exception", e);
                if (callback != null) {
                    mainHandler.post(() -> callback.onError(0, "接続エラー: " + e.getMessage()));
                }
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    /**
     * Executes a compression request to summarize older conversations.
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
                JSONObject rootJson = new JSONObject();
                JSONObject sysInstObj = new JSONObject();
                JSONArray sysParts = new JSONArray();
                JSONObject sysTextPart = new JSONObject();
                sysTextPart.put("text", compressionSystemInstruction);
                sysParts.put(sysTextPart);
                sysInstObj.put("parts", sysParts);
                rootJson.put("system_instruction", sysInstObj);

                JSONArray contentsArray = new JSONArray();
                JSONObject msgObj = new JSONObject();
                msgObj.put("role", "user");
                JSONArray parts = new JSONArray();
                JSONObject textPart = new JSONObject();
                textPart.put("text", userContent.toString());
                parts.put(textPart);
                msgObj.put("parts", parts);
                contentsArray.put(msgObj);
                rootJson.put("contents", contentsArray);

                JSONObject genConfig = new JSONObject();
                genConfig.put("temperature", 0.2);
                genConfig.put("maxOutputTokens", 800);

                // Official Gemini 3.7 Flash REST thinkingConfig schema
                JSONObject thinkingConfig = new JSONObject();
                thinkingConfig.put("thinkingLevel", "low");
                genConfig.put("thinkingConfig", thinkingConfig);

                rootJson.put("generationConfig", genConfig);

                String responseBody = executeHttpRequestWithRetry(cleanKey, rootJson, null);
                long durationMs = System.currentTimeMillis() - startTime;

                if (responseBody != null) {
                    String aiText = parseGeminiResponse(responseBody);
                    ConversationMemory parsedMemory = parseCompressionJson(aiText);

                    int origTokens = (int) (historyToCompressText.length() * 1.2);
                    int compTokens = (int) (parsedMemory.toPromptContextText().length() * 1.2);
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
     * Sends a chat request to Gemini 3.7 Flash with official REST schema for ultra-fast instant conversational responses.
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
                JSONObject rootJson = buildGenerateRequestBody(systemInstruction, conversationHistory, newUserMessage);

                // Official Gemini 3.7 Flash REST generationConfig
                JSONObject genConfig = new JSONObject();
                genConfig.put("temperature", 0.3);
                genConfig.put("maxOutputTokens", 2000);

                // Official REST property: thinkingConfig with thinkingLevel: "low"
                JSONObject thinkingConfig = new JSONObject();
                thinkingConfig.put("thinkingLevel", "low");
                genConfig.put("thinkingConfig", thinkingConfig);

                rootJson.put("generationConfig", genConfig);

                int historyCount = (conversationHistory != null) ? conversationHistory.size() : 0;
                int estTokens = ConversationCompressionManager.estimateTokens(systemInstruction, conversationHistory, newUserMessage);
                Log.d(TAG, "Gemini request started: model=" + GEMINI_MODEL + ", historyCount=" + historyCount + ", estimatedTokens=" + estTokens + ", thinkingLevel=low");

                String responseBody = executeHttpRequestWithRetry(cleanKey, rootJson, callback);
                long durationMs = System.currentTimeMillis() - startTime;

                if (responseBody != null) {
                    String aiText = parseGeminiResponse(responseBody);
                    if (aiText != null && !aiText.trim().isEmpty()) {
                        Log.d(TAG, "Gemini response received in " + durationMs + "ms, length=" + aiText.length());
                        postSuccess(callback, aiText.trim());
                    } else {
                        Log.w(TAG, "Gemini empty candidate response in " + durationMs + "ms");
                        postError(callback, "Geminiから有効な回答が得られませんでした。");
                    }
                }
            } catch (Exception e) {
                long durationMs = System.currentTimeMillis() - startTime;
                Log.e(TAG, "Gemini generateChatContent error after " + durationMs + "ms", e);
                postError(callback, "リクエスト処理エラー: " + e.getMessage());
            }
        });
    }

    /**
     * Executes HTTP POST request.
     * Retries on HTTP 503 (UNAVAILABLE) with exponential backoff.
     * Accurately classifies and reports distinct HTTP error codes.
     */
    private String executeHttpRequestWithRetry(String apiKey, JSONObject requestJson, GeminiCallback callback) throws Exception {
        byte[] postData = requestJson.toString().getBytes(StandardCharsets.UTF_8);

        for (int attempt = 1; attempt <= MAX_503_RETRIES + 1; attempt++) {
            HttpURLConnection conn = null;
            long attemptStart = System.currentTimeMillis();
            try {
                URL url = new URL(BASE_GENERATE_URL + "?key=" + apiKey.trim());
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                conn.setRequestProperty("Connection", "keep-alive");
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                conn.setDoOutput(true);

                try (OutputStream os = conn.getOutputStream()) {
                    os.write(postData);
                    os.flush();
                }

                int responseCode = conn.getResponseCode();
                long attemptDuration = System.currentTimeMillis() - attemptStart;
                Log.d(TAG, "Gemini 3.7 Flash HTTP " + responseCode + " (Attempt " + attempt + ", " + attemptDuration + "ms)");

                if (responseCode == HttpURLConnection.HTTP_OK) {
                    return readStream(conn.getInputStream());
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
                String errBody = readStream(conn.getErrorStream());
                Log.e(TAG, "Gemini API error (HTTP " + responseCode + "): " + errBody);

                String classifiedMessage = classifyErrorMessage(responseCode, errBody);
                postError(callback, classifiedMessage);
                return null;

            } catch (java.net.SocketTimeoutException e) {
                long duration = System.currentTimeMillis() - attemptStart;
                Log.w(TAG, "SocketTimeoutException after " + duration + "ms (Attempt " + attempt + ")");
                postError(callback, "Gemini APIへの接続がタイムアウトしました。通信環境を確認のうえ再送してください。");
                return null;
            } catch (java.io.IOException e) {
                long duration = System.currentTimeMillis() - attemptStart;
                Log.w(TAG, "IOException (" + e.getMessage() + ") after " + duration + "ms");
                postError(callback, "ネットワーク通信エラーが発生しました。インターネット接続を確認してください。");
                return null;
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
        return null;
    }

    /**
     * Accurately classifies HTTP status codes and error bodies into specific, helpful user error messages.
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
     * Builds request JSON ensuring strict Gemini multi-turn role alternation rules.
     * Excludes SYSTEM / Error messages and guarantees no consecutive duplicate roles.
     */
    private JSONObject buildGenerateRequestBody(String systemInstruction,
                                                List<ChatMessage> conversationHistory,
                                                String newUserMessage) throws Exception {
        JSONObject rootJson = new JSONObject();

        if (systemInstruction != null && !systemInstruction.trim().isEmpty()) {
            JSONObject sysInstObj = new JSONObject();
            JSONArray sysParts = new JSONArray();
            JSONObject sysTextPart = new JSONObject();
            sysTextPart.put("text", systemInstruction.trim());
            sysParts.put(sysTextPart);
            sysInstObj.put("parts", sysParts);
            rootJson.put("system_instruction", sysInstObj);
        }

        JSONArray contentsArray = new JSONArray();
        String lastRole = null;

        // 1. Add valid historical turns (filter out SYSTEM and Error messages)
        if (conversationHistory != null) {
            for (int i = 0; i < conversationHistory.size(); i++) {
                ChatMessage msg = conversationHistory.get(i);
                if (msg == null || msg.isError() || msg.getSender() == ChatMessage.Sender.SYSTEM) {
                    continue;
                }

                String text = msg.getText() != null ? msg.getText().trim() : "";
                if (text.isEmpty()) continue;

                String role = (msg.getSender() == ChatMessage.Sender.USER) ? "user" : "model";

                // Prevent consecutive identical roles
                if (role.equals(lastRole)) {
                    continue;
                }

                JSONObject msgObj = new JSONObject();
                msgObj.put("role", role);
                JSONArray parts = new JSONArray();
                JSONObject textPart = new JSONObject();
                textPart.put("text", text);
                parts.put(textPart);
                msgObj.put("parts", parts);

                contentsArray.put(msgObj);
                lastRole = role;
            }
        }

        // 2. Add current user message only if not already appended
        if (newUserMessage != null && !newUserMessage.trim().isEmpty()) {
            String trimmedNewMsg = newUserMessage.trim();
            if (!"user".equals(lastRole)) {
                JSONObject currentMsgObj = new JSONObject();
                currentMsgObj.put("role", "user");
                JSONArray currentParts = new JSONArray();
                JSONObject currentTextPart = new JSONObject();
                currentTextPart.put("text", trimmedNewMsg);
                currentParts.put(currentTextPart);
                currentMsgObj.put("parts", currentParts);
                contentsArray.put(currentMsgObj);
            }
        }

        // If contents is completely empty, add a minimal user prompt
        if (contentsArray.length() == 0) {
            JSONObject defaultMsg = new JSONObject();
            defaultMsg.put("role", "user");
            JSONArray parts = new JSONArray();
            JSONObject textPart = new JSONObject();
            textPart.put("text", "こんにちは");
            parts.put(textPart);
            defaultMsg.put("parts", parts);
            contentsArray.put(defaultMsg);
        }

        rootJson.put("contents", contentsArray);
        return rootJson;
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

    private String parseGeminiResponse(String jsonString) {
        try {
            JSONObject root = new JSONObject(jsonString);
            JSONArray candidates = root.optJSONArray("candidates");
            if (candidates != null && candidates.length() > 0) {
                JSONObject firstCandidate = candidates.getJSONObject(0);
                JSONObject content = firstCandidate.optJSONObject("content");
                if (content != null) {
                    JSONArray parts = content.optJSONArray("parts");
                    if (parts != null && parts.length() > 0) {
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < parts.length(); i++) {
                            JSONObject p = parts.getJSONObject(i);
                            if (p.has("text")) {
                                sb.append(p.getString("text"));
                            }
                        }
                        return sb.toString();
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to parse Gemini response JSON", e);
        }
        return null;
    }

    private String readStream(InputStream is) {
        if (is == null) return "";
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append("\n");
            }
            return sb.toString();
        } catch (Exception e) {
            Log.e(TAG, "Error reading response stream", e);
            return "";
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
