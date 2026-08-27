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
 * Implements exponential backoff with jitter retry on HTTP 503 (UNAVAILABLE) and transient 5xx/408 errors.
 * Guarantees strictly valid alternating contents roles for Gemini multiturn API.
 */
public class GeminiClient {
    private static final String TAG = "GeminiClient";

    // 1. Centralized Model Identifier - Fixed to official gemini-3.7-flash
    public static final String GEMINI_MODEL = "gemini-3.7-flash";
    private static final String BASE_GENERATE_URL = "https://generativelanguage.googleapis.com/v1beta/models/" + GEMINI_MODEL + ":generateContent";
    private static final String BASE_COUNT_URL = "https://generativelanguage.googleapis.com/v1beta/models/" + GEMINI_MODEL + ":countTokens";

    // Retry Configuration for transient errors
    private static final int MAX_RETRIES = 3;
    private static final long INITIAL_RETRY_DELAY_MS = 1000L;
    private static final int TIMEOUT_MS = 25000;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public interface GeminiCallback {
        void onSuccess(String responseText);
        void onError(String errorMessage);
        default void onRetry(int attempt, int maxRetries, long delayMs) {}
    }

    public interface TokenCountCallback {
        void onSuccess(int totalTokens);
        void onError(String errorMessage);
    }

    public interface CompressionCallback {
        void onSuccess(ConversationMemory compressedMemory, int originalTokens, int compressedTokens);
        void onError(String errorMessage);
    }

    /**
     * Counts the total input tokens for a given prompt and conversation context using countTokens API.
     */
    public void countTokens(String apiKey,
                            String systemInstruction,
                            List<ChatMessage> conversationHistory,
                            String newUserMessage,
                            TokenCountCallback callback) {

        if (apiKey == null || apiKey.trim().isEmpty()) {
            if (callback != null) callback.onError("API key not set");
            return;
        }

        executor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(BASE_COUNT_URL + "?key=" + apiKey.trim());
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                conn.setConnectTimeout(TIMEOUT_MS);
                conn.setReadTimeout(TIMEOUT_MS);
                conn.setDoOutput(true);

                JSONObject rootJson = buildGenerateRequestBody(systemInstruction, conversationHistory, newUserMessage);

                byte[] postData = rootJson.toString().getBytes(StandardCharsets.UTF_8);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(postData);
                    os.flush();
                }

                int responseCode = conn.getResponseCode();
                if (responseCode == HttpURLConnection.HTTP_OK) {
                    String responseBody = readStream(conn.getInputStream());
                    JSONObject respJson = new JSONObject(responseBody);
                    int totalTokens = respJson.optInt("totalTokens", 0);
                    Log.d(TAG, "countTokens result (model " + GEMINI_MODEL + "): totalTokens=" + totalTokens);
                    if (callback != null) {
                        mainHandler.post(() -> callback.onSuccess(totalTokens));
                    }
                } else {
                    String errBody = readStream(conn.getErrorStream());
                    Log.w(TAG, "countTokens failed with HTTP " + responseCode + ": " + errBody);
                    if (callback != null) {
                        mainHandler.post(() -> callback.onError("Token count HTTP error: " + responseCode));
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Failed to execute countTokens API", e);
                if (callback != null) {
                    mainHandler.post(() -> callback.onError(e.getMessage()));
                }
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    /**
     * Executes a compression request to summarize older conversations with retry safety.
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
                rootJson.put("generationConfig", genConfig);

                String responseBody = executeHttpRequestWithRetry(apiKey, rootJson, null);
                if (responseBody != null) {
                    String aiText = parseGeminiResponse(responseBody);
                    ConversationMemory parsedMemory = parseCompressionJson(aiText);

                    int origTokens = (int) (historyToCompressText.length() * 1.2);
                    int compTokens = (int) (parsedMemory.toPromptContextText().length() * 1.2);
                    Log.d(TAG, "Compression successful on " + GEMINI_MODEL + ": origTokens~" + origTokens + ", compTokens~" + compTokens);

                    if (callback != null) {
                        mainHandler.post(() -> callback.onSuccess(parsedMemory, origTokens, compTokens));
                    }
                } else {
                    if (callback != null) {
                        mainHandler.post(() -> callback.onError("Compression request failed after retries"));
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
     * Sends a chat request to Gemini 3.7 Flash with automatic retry on 503 / transient errors.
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
            try {
                JSONObject rootJson = buildGenerateRequestBody(systemInstruction, conversationHistory, newUserMessage);

                // Gemini 3.7 Flash generation config
                JSONObject genConfig = new JSONObject();
                genConfig.put("temperature", 0.3);
                genConfig.put("maxOutputTokens", 2000);
                rootJson.put("generationConfig", genConfig);

                String responseBody = executeHttpRequestWithRetry(apiKey, rootJson, callback);
                if (responseBody != null) {
                    String aiText = parseGeminiResponse(responseBody);
                    if (aiText != null && !aiText.trim().isEmpty()) {
                        postSuccess(callback, aiText.trim());
                    } else {
                        postError(callback, "Geminiから有効な回答が得られませんでした。");
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "Gemini generateChatContent error", e);
                postError(callback, "リクエスト作成エラーが発生しました: " + e.getMessage());
            }
        });
    }

    /**
     * Executes HTTP POST request with Exponential Backoff + Jitter retry on HTTP 503, 408, and transient 5xx.
     */
    private String executeHttpRequestWithRetry(String apiKey, JSONObject requestJson, GeminiCallback callback) throws Exception {
        byte[] postData = requestJson.toString().getBytes(StandardCharsets.UTF_8);

        for (int attempt = 1; attempt <= MAX_RETRIES + 1; attempt++) {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(BASE_GENERATE_URL + "?key=" + apiKey.trim());
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                conn.setConnectTimeout(TIMEOUT_MS);
                conn.setReadTimeout(TIMEOUT_MS);
                conn.setDoOutput(true);

                try (OutputStream os = conn.getOutputStream()) {
                    os.write(postData);
                    os.flush();
                }

                int responseCode = conn.getResponseCode();
                Log.d(TAG, "Gemini 3.7 Flash HTTP Response Code: " + responseCode + " (Attempt " + attempt + ")");

                if (responseCode == HttpURLConnection.HTTP_OK) {
                    return readStream(conn.getInputStream());
                }

                // Check if error is retryable (503 UNAVAILABLE, 408 TIMEOUT, 500/502/504 SERVER ERRORS)
                boolean isRetryable = (responseCode == 503 || responseCode == 408 || responseCode == 500 || responseCode == 502 || responseCode == 504);

                if (isRetryable && attempt <= MAX_RETRIES) {
                    // Exponential backoff: 1s * 2^(attempt-1) + jitter (0~500ms)
                    long backoff = (long) (INITIAL_RETRY_DELAY_MS * Math.pow(2, attempt - 1));
                    long jitter = (long) (Math.random() * 500);
                    long delayMs = backoff + jitter;

                    Log.w(TAG, "Transient HTTP " + responseCode + " received. Retrying in " + delayMs + "ms (Attempt " + attempt + "/" + MAX_RETRIES + ")");

                    final int currentAttempt = attempt;
                    final long currentDelayMs = delayMs;
                    if (callback != null) {
                        mainHandler.post(() -> callback.onRetry(currentAttempt, MAX_RETRIES, currentDelayMs));
                    }

                    Thread.sleep(delayMs);
                    continue; // Retry
                }

                // Non-retryable or retries exhausted
                String errBody = readStream(conn.getErrorStream());
                Log.e(TAG, "Gemini API error (HTTP " + responseCode + "): " + errBody);

                if (responseCode == 400 || responseCode == 403) {
                    postError(callback, "APIリクエスト形式が不正、またはAPIキーが無効です。");
                } else if (responseCode == 429) {
                    postError(callback, "APIの利用制限（レートリミット）に達しました。しばらく待ってから再度お試しください。");
                } else if (responseCode == 503) {
                    postError(callback, "Geminiサーバーが一時的に混雑しています。しばらくしてからもう一度お試しください。");
                } else {
                    postError(callback, "Gemini APIとの通信に失敗しました (エラーコード: " + responseCode + ")。");
                }
                return null;

            } catch (java.net.SocketTimeoutException e) {
                if (attempt <= MAX_RETRIES) {
                    long delayMs = (long) (INITIAL_RETRY_DELAY_MS * Math.pow(2, attempt - 1)) + (long) (Math.random() * 500);
                    Log.w(TAG, "SocketTimeoutException. Retrying in " + delayMs + "ms (Attempt " + attempt + "/" + MAX_RETRIES + ")");
                    final int currentAttempt = attempt;
                    final long currentDelayMs = delayMs;
                    if (callback != null) {
                        mainHandler.post(() -> callback.onRetry(currentAttempt, MAX_RETRIES, currentDelayMs));
                    }
                    Thread.sleep(delayMs);
                    continue;
                }
                postError(callback, "Gemini APIへの接続がタイムアウトしました。通信環境を確認してください。");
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
                    Log.d(TAG, "Skipping consecutive identical role: " + role);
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
            // If last added was user, don't duplicate; otherwise append as user turn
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

        // If contents is completely empty (e.g. initial greeting call), add a minimal user prompt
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
