package com.example.trigger_timer.ai;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Async client for Google Gemini API (gemini-1.5-flash / gemini-2.0-flash).
 * Executes requests in a background thread pool and posts responses to the main UI thread.
 */
public class GeminiClient {
    private static final String TAG = "GeminiClient";
    private static final String GEMINI_MODEL = "gemini-3.7-flash";
    private static final String BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models/" + GEMINI_MODEL + ":generateContent";

    private static final int TIMEOUT_MS = 20000;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public interface GeminiCallback {
        void onSuccess(String responseText);
        void onError(String errorMessage);
    }

    /**
     * Sends a chat request to Gemini API asynchronously.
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
            HttpURLConnection conn = null;
            try {
                URL url = new URL(BASE_URL + "?key=" + apiKey.trim());
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                conn.setConnectTimeout(TIMEOUT_MS);
                conn.setReadTimeout(TIMEOUT_MS);
                conn.setDoOutput(true);

                JSONObject rootJson = new JSONObject();

                // 1. System Instruction
                if (systemInstruction != null && !systemInstruction.isEmpty()) {
                    JSONObject sysInstObj = new JSONObject();
                    JSONArray sysParts = new JSONArray();
                    JSONObject sysTextPart = new JSONObject();
                    sysTextPart.put("text", systemInstruction);
                    sysParts.put(sysTextPart);
                    sysInstObj.put("parts", sysParts);
                    rootJson.put("system_instruction", sysInstObj);
                }

                // 2. Contents (Multi-turn conversation history + new message)
                JSONArray contentsArray = new JSONArray();

                if (conversationHistory != null) {
                    // Send up to recent 10 messages for context efficiency
                    int startIdx = Math.max(0, conversationHistory.size() - 10);
                    for (int i = startIdx; i < conversationHistory.size(); i++) {
                        ChatMessage msg = conversationHistory.get(i);
                        if (msg.isError()) continue;

                        JSONObject msgObj = new JSONObject();
                        msgObj.put("role", msg.getSender() == ChatMessage.Sender.USER ? "user" : "model");
                        JSONArray parts = new JSONArray();
                        JSONObject textPart = new JSONObject();
                        textPart.put("text", msg.getText());
                        parts.put(textPart);
                        msgObj.put("parts", parts);
                        contentsArray.put(msgObj);
                    }
                }

                // Add current new user message
                JSONObject currentMsgObj = new JSONObject();
                currentMsgObj.put("role", "user");
                JSONArray currentParts = new JSONArray();
                JSONObject currentTextPart = new JSONObject();
                currentTextPart.put("text", newUserMessage);
                currentParts.put(currentTextPart);
                currentMsgObj.put("parts", currentParts);
                contentsArray.put(currentMsgObj);

                rootJson.put("contents", contentsArray);

                // 3. Generation Config
                JSONObject genConfig = new JSONObject();
                genConfig.put("temperature", 0.3); // Low temperature for high factual accuracy
                genConfig.put("maxOutputTokens", 1200);
                rootJson.put("generationConfig", genConfig);

                byte[] postData = rootJson.toString().getBytes(StandardCharsets.UTF_8);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(postData);
                    os.flush();
                }

                int responseCode = conn.getResponseCode();
                Log.d(TAG, "Gemini API HTTP Response Code: " + responseCode);

                if (responseCode == HttpURLConnection.HTTP_OK) {
                    String responseBody = readStream(conn.getInputStream());
                    String aiText = parseGeminiResponse(responseBody);
                    if (aiText != null && !aiText.trim().isEmpty()) {
                        postSuccess(callback, aiText.trim());
                    } else {
                        postError(callback, "Geminiから有効な回答が得られませんでした。");
                    }
                } else {
                    String errBody = readStream(conn.getErrorStream());
                    Log.e(TAG, "Gemini API error code: " + responseCode);
                    if (responseCode == 400 || responseCode == 403) {
                        postError(callback, "APIキーが無効、またはリクエスト形式が不正です。設定からAPIキーを確認してください。");
                    } else if (responseCode == 429) {
                        postError(callback, "APIの利用制限（レートリミット）に達しました。しばらく待ってから再度お試しください。");
                    } else {
                        postError(callback, "Gemini APIとの通信に失敗しました (エラーコード: " + responseCode + ")。");
                    }
                }

            } catch (java.net.SocketTimeoutException e) {
                Log.e(TAG, "Gemini API request timed out", e);
                postError(callback, "Gemini APIへの接続がタイムアウトしました。通信環境を確認してください。");
            } catch (Exception e) {
                Log.e(TAG, "Gemini API connection error", e);
                postError(callback, "ネットワークエラーが発生しました。インターネット接続を確認してください。");
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        });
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
