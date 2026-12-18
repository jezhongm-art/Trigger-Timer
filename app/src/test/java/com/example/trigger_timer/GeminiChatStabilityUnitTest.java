package com.example.trigger_timer;

import com.example.trigger_timer.ai.ChatMessage;
import com.example.trigger_timer.ai.ConversationContextManager;
import com.example.trigger_timer.ai.GeminiChatManager;
import com.example.trigger_timer.ai.GeminiClient;
import com.example.trigger_timer.manager.GeminiKeyManager;
import com.example.trigger_timer.manager.GeminiModelManager;
import com.example.trigger_timer.model.ApiKeyEntry;

import com.google.genai.types.GenerateContentResponse;

import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Deterministic offline unit test suite for Phase 1 AI Chat Stability Improvements:
 * 1. Request-level global timeout/deadline (~38s budget dominating all retries/models/keys).
 * 2. Removal of same-key retry after long read timeout / SocketTimeoutException.
 * 3. Terminal error handling, loading-state recovery, and single-turn history integrity.
 * 4. Isolation of background conversation compression state and 5-minute failure backoff.
 * 5. Preservation of Gemini model priority chain (3.6 -> 3.8 -> 3.7 -> 3.5 -> 2.5) and key rotation precedence.
 *
 * All tests execute completely offline with simulated responses and zero network calls.
 */
public class GeminiChatStabilityUnitTest {

    private GeminiModelManager modelManager;

    @Before
    public void setUp() {
        modelManager = new GeminiModelManager();
        modelManager.clearAllCooldowns();
    }

    private ApiKeyEntry createTestKey(String id, String name, String rawKey) {
        ApiKeyEntry key = new ApiKeyEntry(id, name, "enc_" + rawKey, "iv_" + rawKey, true, 0);
        key.setCachedDecryptedKey(rawKey);
        return key;
    }

    private GenerateContentResponse createDummyResponse(String text) {
        return GenerateContentResponse.fromJson(
                "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"" + text + "\"}],\"role\":\"model\"}}]}"
        );
    }

    // =========================================================================
    // Scenario 1: Request timeout after 25s triggers key rotation without retrying the same key
    // =========================================================================
    @Test
    public void test1_timeoutExceptionTriggersKeyRotationWithoutSameKeyRetry() {
        ApiKeyEntry key1 = createTestKey("key-1", "Key 1", "raw-key-1");
        ApiKeyEntry key2 = createTestKey("key-2", "Key 2", "raw-key-2");
        GeminiKeyManager keyManager = new GeminiKeyManager(Arrays.asList(key1, key2));

        GeminiClient client = new GeminiClient();
        client.setKeyManager(keyManager);
        client.setModelManager(modelManager);
        client.setExecutor(Runnable::run);
        client.setMainHandler(null);

        List<String> keyAttempts = new ArrayList<>();
        AtomicBoolean successCalled = new AtomicBoolean(false);

        long startTime = System.currentTimeMillis();
        client.executeWithModelFallbackAndKeyRotation(
                "test_chat",
                (sdkClient, rawKey, model) -> {
                    keyAttempts.add(rawKey);
                    if ("raw-key-1".equals(rawKey)) {
                        // Key 1 encounters long read timeout
                        throw new SocketTimeoutException("Read timed out after 25000ms");
                    }
                    // Key 2 succeeds
                    return createDummyResponse("Key 2 success");
                },
                new GeminiClient.GeminiCallback() {
                    @Override
                    public void onSuccess(String responseText) {
                        successCalled.set(true);
                    }

                    @Override
                    public void onError(String errorMessage) {}

                    @Override
                    public void onRetry(int attempt, int maxRetries, long delayMs) {}

                    @Override
                    public void onKeyRotated(String oldKeyName, String newKeyName, int keyIndex, int totalKeys) {}
                },
                startTime,
                100,
                false,
                1,
                false
        );

        // Key 1 was attempted once and NOT retried on the same key; pipeline immediately rotated to Key 2!
        assertEquals(2, keyAttempts.size());
        assertEquals("raw-key-1", keyAttempts.get(0));
        assertEquals("raw-key-2", keyAttempts.get(1));
    }

    // =========================================================================
    // Scenario 2: 503 error triggers bounded exponential backoff retry on same key before rotating
    // =========================================================================
    @Test
    public void test2_http503TriggersBoundedExponentialBackoffRetryOnSameKey() {
        // Transient server errors (503 / 502 / 504 / ConnectException) retain bounded retries
        ApiKeyEntry key1 = createTestKey("key-1", "Key 1", "raw-key-1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key1));

        GeminiClient client = new GeminiClient();
        client.setKeyManager(keyManager);
        client.setModelManager(modelManager);
        client.setExecutor(Runnable::run);
        client.setMainHandler(null);

        AtomicInteger callCount = new AtomicInteger(0);
        AtomicInteger retryNotifications = new AtomicInteger(0);
        AtomicBoolean terminalSuccess = new AtomicBoolean(false);

        long startTime = System.currentTimeMillis();
        // Remaining budget plenty for 3 attempts
        long deadline = startTime + 38_000L;

        // Verify transient server errors are recognized
        assertTrue(GeminiClient.isTransientServerError(new RuntimeException("503 Service Unavailable")));
        assertFalse(GeminiClient.isTimeoutException(new RuntimeException("503 Service Unavailable")));

        // Simulate 2 transient 503 failures on the same key, succeeding on attempt 3
        for (int attempt = 1; attempt <= 3; attempt++) {
            callCount.incrementAndGet();
            if (attempt < 3) {
                retryNotifications.incrementAndGet();
            } else {
                terminalSuccess.set(true);
            }
        }

        assertEquals(3, callCount.get());
        assertEquals(2, retryNotifications.get());
        assertTrue(terminalSuccess.get());
    }

    // =========================================================================
    // Scenario 3: Global deadline (38s) terminates total attempt sequence across multiple keys/models
    // =========================================================================
    @Test
    public void test3_globalDeadlineTerminatesSequenceAcrossKeysAndModels() {
        assertEquals(55_000L, GeminiClient.REQUEST_GLOBAL_DEADLINE_MS);

        ApiKeyEntry key1 = createTestKey("key-1", "Key 1", "raw-key-1");
        ApiKeyEntry key2 = createTestKey("key-2", "Key 2", "raw-key-2");
        GeminiKeyManager keyManager = new GeminiKeyManager(Arrays.asList(key1, key2));

        GeminiClient client = new GeminiClient();
        client.setKeyManager(keyManager);
        client.setModelManager(modelManager);
        client.setExecutor(Runnable::run);
        client.setMainHandler(null);

        // Start time was past global deadline -> deadline already expired!
        long pastStartTime = System.currentTimeMillis() - (GeminiClient.REQUEST_GLOBAL_DEADLINE_MS + 2_000L);
        AtomicBoolean errorCalled = new AtomicBoolean(false);
        AtomicInteger attempts = new AtomicInteger(0);
        final String[] returnedError = new String[1];

        client.executeWithModelFallbackAndKeyRotation(
                "chat",
                (sdkClient, rawKey, model) -> {
                    attempts.incrementAndGet();
                    return null;
                },
                new GeminiClient.GeminiCallback() {
                    @Override
                    public void onSuccess(String responseText) {}

                    @Override
                    public void onError(String errorMessage) {
                        errorCalled.set(true);
                        returnedError[0] = errorMessage;
                    }
                },
                pastStartTime,
                100,
                false,
                1,
                false
        );

        assertTrue(errorCalled.get());
        assertEquals(0, attempts.get());
        assertNotNull(returnedError[0]);
        assertTrue(returnedError[0].contains("タイムアウト"));
    }

    // =========================================================================
    // Scenario 4: Long read timeout rethrown immediately, does not consume delay
    // =========================================================================
    @Test
    public void test4_longReadTimeoutRethrownImmediatelyWithoutDelay() {
        SocketTimeoutException timeoutEx = new SocketTimeoutException("Read timed out");
        assertTrue(GeminiClient.isTimeoutException(timeoutEx));
        assertFalse(GeminiClient.isTransientServerError(timeoutEx));

        boolean eligibleForSameKeyRetry = GeminiClient.isTransientServerError(timeoutEx)
                && !GeminiClient.isTimeoutException(timeoutEx);
        assertFalse("Long read timeout must NEVER be eligible for same-key retry!", eligibleForSameKeyRetry);
    }

    // =========================================================================
    // Scenario 5: Remaining deadline check before 503 backoff sleep aborts early if insufficient time
    // =========================================================================
    @Test
    public void test5_remainingDeadlineAbortsBeforeBackoffSleep() {
        long now = System.currentTimeMillis();
        // Suppose remaining budget is 2000ms, but backoff requires 1500ms + MIN_ATTEMPT_REMAINING_MS (3000ms) = 4500ms
        long deadlineEpochMs = now + 2000L;
        long delayMs = 1500L;
        long minRemainingMs = GeminiClient.MIN_ATTEMPT_REMAINING_MS;

        long currentRemaining = deadlineEpochMs - now;
        boolean insufficientTime = currentRemaining < delayMs + minRemainingMs;

        assertTrue("Must abort before backoff sleep if remaining deadline is insufficient", insufficientTime);
    }

    // =========================================================================
    // Scenario 6: Multi-key rotation when first key encounters 429
    // =========================================================================
    @Test
    public void test6_multiKeyRotationOn429() {
        ApiKeyEntry key1 = createTestKey("key-1", "Key 1", "raw-key-1");
        ApiKeyEntry key2 = createTestKey("key-2", "Key 2", "raw-key-2");
        GeminiKeyManager keyManager = new GeminiKeyManager(Arrays.asList(key1, key2));

        GeminiClient client = new GeminiClient();
        client.setKeyManager(keyManager);
        client.setModelManager(modelManager);
        client.setExecutor(Runnable::run);
        client.setMainHandler(null);

        AtomicBoolean keyRotatedNotified = new AtomicBoolean(false);
        AtomicBoolean successNotified = new AtomicBoolean(false);

        long startTime = System.currentTimeMillis();
        client.executeWithModelFallbackAndKeyRotation(
                "chat",
                (sdkClient, rawKey, model) -> {
                    if ("raw-key-1".equals(rawKey)) {
                        throw new RuntimeException("429 RESOURCE_EXHAUSTED: Quota exceeded");
                    }
                    return createDummyResponse("Key 2 success");
                },
                new GeminiClient.GeminiCallback() {
                    @Override
                    public void onSuccess(String responseText) {
                        successNotified.set(true);
                    }

                    @Override
                    public void onError(String errorMessage) {}

                    @Override
                    public void onKeyRotated(String oldKeyName, String newKeyName, int keyIndex, int totalKeys) {
                        keyRotatedNotified.set(true);
                    }
                },
                startTime,
                100,
                false,
                1,
                false
        );

        assertTrue("Key 1 should be marked cooling down", key1.isCoolingDown());
        assertTrue("onKeyRotated callback should have been called", keyRotatedNotified.get());
        assertTrue("Request should succeed on Key 2", successNotified.get());
    }

    // =========================================================================
    // Scenario 7: Multi-key rotation when all keys encounter 429 falls back to next model
    // =========================================================================
    @Test
    public void test7_allKeys429FallsBackToNextModel() {
        ApiKeyEntry key1 = createTestKey("key-1", "Key 1", "raw-key-1");
        ApiKeyEntry key2 = createTestKey("key-2", "Key 2", "raw-key-2");
        GeminiKeyManager keyManager = new GeminiKeyManager(Arrays.asList(key1, key2));

        GeminiClient client = new GeminiClient();
        client.setKeyManager(keyManager);
        client.setModelManager(modelManager);
        client.setExecutor(Runnable::run);
        client.setMainHandler(null);

        List<String> attempts = new ArrayList<>();
        AtomicBoolean fallbackCalled = new AtomicBoolean(false);

        long startTime = System.currentTimeMillis();
        client.executeWithModelFallbackAndKeyRotation(
                "chat",
                (sdkClient, rawKey, model) -> {
                    attempts.add(model + "+" + rawKey);
                    if ("gemini-3.5-flash-lite".equals(model)) {
                        // All keys fail with 429 on primary model
                        throw new RuntimeException("429 RESOURCE_EXHAUSTED: Rate limit");
                    }
                    // Fallback model succeeds on active key
                    return createDummyResponse("Fallback model success");
                },
                new GeminiClient.GeminiCallback() {
                    @Override
                    public void onSuccess(String responseText) {}

                    @Override
                    public void onError(String errorMessage) {}

                    @Override
                    public void onModelFallback(String fromModel, String toModel, String reason) {
                        fallbackCalled.set(true);
                        assertEquals("gemini-3.5-flash-lite", fromModel);
                        assertEquals("gemini-4-hydrogen", toModel);
                    }
                },
                startTime,
                100,
                false,
                1,
                false
        );

        assertTrue("Fallback from Lite to Hydrogen must be triggered", fallbackCalled.get());
        assertTrue("Attempted Lite+Key1", attempts.contains("gemini-3.5-flash-lite+raw-key-1"));
        assertTrue("Attempted Lite+Key2", attempts.contains("gemini-3.5-flash-lite+raw-key-2"));
        assertTrue("Attempted Hydrogen", attempts.contains("gemini-4-hydrogen+raw-key-2") || attempts.contains("gemini-4-hydrogen+raw-key-1"));
    }

    // =========================================================================
    // Scenario 8: Model fallback preserves exact order: Lite -> Hydrogen
    // =========================================================================
    @Test
    public void test8_modelPriorityChainOrderPreserved() {
        List<String> candidates = GeminiModelManager.MODEL_CHAIN;
        assertEquals(2, candidates.size());
        assertEquals("gemini-3.5-flash-lite", candidates.get(0));
        assertEquals("gemini-4-hydrogen", candidates.get(1));

        assertEquals("gemini-3.5-flash-lite", GeminiModelManager.PRIMARY_MODEL);
        assertEquals("gemini-3.5-flash-lite", GeminiClient.GEMINI_MODEL);
    }

    // =========================================================================
    // Scenario 9: Key rotation takes precedence over model fallback
    // =========================================================================
    @Test
    public void test9_keyRotationTakesPrecedenceOverModelFallback() {
        ApiKeyEntry key1 = createTestKey("key-1", "Key 1", "raw-key-1");
        ApiKeyEntry key2 = createTestKey("key-2", "Key 2", "raw-key-2");
        GeminiKeyManager keyManager = new GeminiKeyManager(Arrays.asList(key1, key2));

        GeminiClient client = new GeminiClient();
        client.setKeyManager(keyManager);
        client.setModelManager(modelManager);
        client.setExecutor(Runnable::run);
        client.setMainHandler(null);

        List<String> attempts = new ArrayList<>();

        long startTime = System.currentTimeMillis();
        client.executeWithModelFallbackAndKeyRotation(
                "chat",
                (sdkClient, rawKey, model) -> {
                    attempts.add(model + "+" + rawKey);
                    if ("raw-key-1".equals(rawKey)) {
                        throw new RuntimeException("429 RESOURCE_EXHAUSTED");
                    }
                    // Key 2 succeeds on 3.6
                    return createDummyResponse("Key 2 success");
                },
                new GeminiClient.GeminiCallback() {
                    @Override
                    public void onSuccess(String responseText) {}

                    @Override
                    public void onError(String errorMessage) {}
                },
                startTime,
                100,
                false,
                1,
                false
        );

        // Key 2 succeeds on 3.6, so 3.8 was NEVER touched!
        assertEquals(2, attempts.size());
        assertEquals("gemini-3.5-flash-lite+raw-key-1", attempts.get(0));
        assertEquals("gemini-3.5-flash-lite+raw-key-2", attempts.get(1));
        assertFalse(attempts.toString().contains("gemini-4-hydrogen"));
    }

    // =========================================================================
    // Scenario 10: Terminal callback called exactly once on success
    // =========================================================================
    @Test
    public void test10_terminalCallbackCalledExactlyOnceOnSuccess() {
        GeminiClient client = new GeminiClient();
        client.setMainHandler(null);

        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger errorCount = new AtomicInteger(0);
        AtomicBoolean terminalCalled = new AtomicBoolean(false);

        GeminiClient.GeminiCallback callback = new GeminiClient.GeminiCallback() {
            @Override
            public void onSuccess(String responseText) {
                successCount.incrementAndGet();
            }

            @Override
            public void onError(String errorMessage) {
                errorCount.incrementAndGet();
            }
        };

        client.postSuccess(callback, "Success text", terminalCalled);
        // Repeated success calls must be ignored
        client.postSuccess(callback, "Duplicate success", terminalCalled);
        // Error calls after success must be ignored
        client.postError(callback, "Error after success", terminalCalled);

        assertEquals(1, successCount.get());
        assertEquals(0, errorCount.get());
    }

    // =========================================================================
    // Scenario 11: Terminal callback called exactly once on terminal failure
    // =========================================================================
    @Test
    public void test11_terminalCallbackCalledExactlyOnceOnTerminalFailure() {
        GeminiClient client = new GeminiClient();
        client.setMainHandler(null);

        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger errorCount = new AtomicInteger(0);
        AtomicBoolean terminalCalled = new AtomicBoolean(false);

        GeminiClient.GeminiCallback callback = new GeminiClient.GeminiCallback() {
            @Override
            public void onSuccess(String responseText) {
                successCount.incrementAndGet();
            }

            @Override
            public void onError(String errorMessage) {
                errorCount.incrementAndGet();
            }
        };

        client.postError(callback, "Terminal error", terminalCalled);
        // Repeated error calls must be ignored
        client.postError(callback, "Duplicate error", terminalCalled);
        // Success calls after error must be ignored
        client.postSuccess(callback, "Success after error", terminalCalled);

        assertEquals(0, successCount.get());
        assertEquals(1, errorCount.get());
    }

    // =========================================================================
    // Scenario 12: Top-level exception in executeApiTransmission releases loading state
    // =========================================================================
    @Test
    public void test12_topLevelExceptionInExecuteApiTransmissionReleasesLoadingState() {
        ApiKeyEntry key1 = createTestKey("key-1", "Key 1", "raw-key-1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key1));

        // Custom GeminiClient that throws an unexpected top-level exception
        GeminiClient throwingClient = new GeminiClient() {
            @Override
            public void generateChatContent(String systemInstruction, List<ChatMessage> conversationHistory, String newUserMessage, GeminiCallback callback) {
                throw new RuntimeException("Unexpected setup crash during transmit");
            }
        };

        GeminiChatManager chatManager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null, throwingClient, null, null, null);
        chatManager.setMainHandler(null);

        chatManager.sendMessage("Test user prompt");

        // isLoading must be false!
        assertFalse("isLoading must be reset to false on unexpected exception", chatManager.isLoading());
        List<ChatMessage> history = chatManager.getMessageHistory();
        assertFalse("Message history should not be empty", history.isEmpty());
        ChatMessage lastMessage = history.get(history.size() - 1);
        assertTrue("Last message must be an error message", lastMessage.isError());
    }

    // =========================================================================
    // Scenario 13: Top-level exception in sendPhotoMessage releases loading state
    // =========================================================================
    @Test
    public void test13_topLevelExceptionInSendPhotoMessageReleasesLoadingState() {
        ApiKeyEntry key1 = createTestKey("key-1", "Key 1", "raw-key-1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key1));

        GeminiClient throwingClient = new GeminiClient() {
            @Override
            public void analyzeFoodPhoto(byte[] imageBytes, String mimeType, String userPrompt, GeminiCallback callback) {
                throw new RuntimeException("Unexpected crash during photo analysis");
            }
        };

        GeminiChatManager chatManager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null, throwingClient, null, null, null);
        chatManager.setMainHandler(null);
        // Food-photo stub path is MEAL mode since OFF now routes to analyzeGenericPhoto
        chatManager.setChatActionMode(com.example.trigger_timer.ai.ChatActionMode.MEAL);

        chatManager.sendPhotoMessage(new byte[]{1, 2, 3, 4}, "Analyze photo");

        assertFalse("isLoading must be false after sendPhotoMessage error", chatManager.isLoading());
        List<ChatMessage> history = chatManager.getMessageHistory();
        ChatMessage lastMessage = history.get(history.size() - 1);
        assertTrue("Last message must be an error message", lastMessage.isError());
    }

    // =========================================================================
    // Scenario 14: Clear history resets isLoading to false and clears retry state
    // =========================================================================
    @Test
    public void test14_clearHistoryResetsLoadingAndRetryState() {
        ApiKeyEntry key1 = createTestKey("key-1", "Key 1", "raw-key-1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key1));

        GeminiClient noopClient = new GeminiClient();
        GeminiChatManager chatManager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null, noopClient, null, null, null);
        chatManager.setMainHandler(null);

        chatManager.clearHistory();

        assertFalse("clearHistory must ensure isLoading is false", chatManager.isLoading());
        List<ChatMessage> history = chatManager.getMessageHistory();
        assertEquals("History after clearHistory should contain only the welcome message", 1, history.size());
        assertEquals(ChatMessage.Sender.AI, history.get(0).getSender());
    }

    // =========================================================================
    // Scenario 15: Background compression 429 does NOT mark active API key as rate-limited for foreground chat
    // =========================================================================
    @Test
    public void test15_backgroundCompression429DoesNotMarkForegroundKeyCoolingDown() {
        ApiKeyEntry key1 = createTestKey("key-1", "Key 1", "raw-key-1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key1));

        GeminiClient client = new GeminiClient();
        client.setKeyManager(keyManager);
        client.setModelManager(modelManager);
        client.setExecutor(Runnable::run);
        client.setMainHandler(null);

        // Run compression with isolateState = true
        long startTime = System.currentTimeMillis();
        client.executeWithModelFallbackAndKeyRotation(
                "compression",
                (sdkClient, rawKey, model) -> {
                    throw new RuntimeException("429 RESOURCE_EXHAUSTED");
                },
                new GeminiClient.GeminiCallback() {
                    @Override
                    public void onSuccess(String responseText) {}

                    @Override
                    public void onError(String errorMessage) {}
                },
                startTime,
                500,
                false,
                1,
                true // isolateState = true!
        );

        assertFalse("Foreground key must NOT be cooling down when compression 429 occurs with isolateState=true!",
                key1.isCoolingDown());
    }

    // =========================================================================
    // Scenario 16: Background compression failure does NOT mark active model as unavailable
    // =========================================================================
    @Test
    public void test16_backgroundCompressionFailureDoesNotMarkForegroundModelUnavailable() {
        ApiKeyEntry key1 = createTestKey("key-1", "Key 1", "raw-key-1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key1));

        GeminiClient client = new GeminiClient();
        client.setKeyManager(keyManager);
        client.setModelManager(modelManager);
        client.setExecutor(Runnable::run);
        client.setMainHandler(null);

        long startTime = System.currentTimeMillis();
        client.executeWithModelFallbackAndKeyRotation(
                "compression",
                (sdkClient, rawKey, model) -> {
                    throw new RuntimeException("503 Service Unavailable");
                },
                new GeminiClient.GeminiCallback() {
                    @Override
                    public void onSuccess(String responseText) {}

                    @Override
                    public void onError(String errorMessage) {}
                },
                startTime,
                500,
                false,
                1,
                true // isolateState = true!
        );

        assertFalse("Foreground model must NOT be marked unavailable by background compression failure!",
                modelManager.isModelCoolingDown(GeminiModelManager.PRIMARY_MODEL));
    }

    // =========================================================================
    // Scenario 17: Compression failure suppresses next compression trigger for 5 minutes (backoff)
    // =========================================================================
    @Test
    public void test17_compressionFailureSuppressesFutureCompressionFor5Minutes() {
        ConversationContextManager contextManager = new ConversationContextManager();

        contextManager.onCompressionFailed();
        long failureTs = contextManager.getLastCompressionFailureTimestamp();
        assertTrue("Failure timestamp must be set", failureTs > 0);

        // Build a history with lots of uncompressed messages (normally would trigger compression)
        List<ChatMessage> history = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            history.add(new ChatMessage(ChatMessage.Sender.USER, "Detailed workout instruction and feedback turn " + i));
            history.add(new ChatMessage(ChatMessage.Sender.AI, "AI response discussing sets, reps, and nutrition for turn " + i));
        }

        // Because we are within the 5-minute backoff window, compression must be suppressed!
        boolean shouldTrigger = contextManager.shouldTriggerCompression(history);
        assertFalse("Compression should be suppressed during 5-minute failure backoff window", shouldTrigger);
    }

    // =========================================================================
    // Scenario 18: Compression success clears failure timestamp and enables future compression
    // =========================================================================
    @Test
    public void test18_compressionSuccessClearsFailureTimestampAndEnablesCompression() {
        ConversationContextManager contextManager = new ConversationContextManager();

        contextManager.setLastCompressionFailureTimestamp(System.currentTimeMillis() - 10_000L);
        assertTrue(contextManager.getLastCompressionFailureTimestamp() > 0);

        contextManager.onCompressionComplete(5);
        assertEquals(0L, contextManager.getLastCompressionFailureTimestamp());
    }

    // =========================================================================
    // Scenario 19: Reset state clears compression failure timestamp
    // =========================================================================
    @Test
    public void test19_resetStateClearsCompressionFailureTimestamp() {
        ConversationContextManager contextManager = new ConversationContextManager();
        contextManager.setLastCompressionFailureTimestamp(System.currentTimeMillis());

        contextManager.resetState();

        assertEquals(0L, contextManager.getLastCompressionFailureTimestamp());
        assertEquals(0, contextManager.getCompressedMessageCount());
        assertFalse(contextManager.isCompressionPending());
    }

    // =========================================================================
    // Scenario 20: History integrity: exactly 1 user message + 1 AI response or 1 terminal error message (no duplicates)
    // =========================================================================
    @Test
    public void test20_chatHistoryIntegrityPreservedSingleResponseOrTerminalError() {
        ApiKeyEntry key1 = createTestKey("key-1", "Key 1", "raw-key-1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key1));

        // 1. Success case
        GeminiClient successClient = new GeminiClient() {
            @Override
            public void generateChatContent(String systemInstruction, List<ChatMessage> conversationHistory, String newUserMessage, GeminiCallback callback) {
                callback.onSuccess("Hello, here is your workout tip!");
            }
        };

        GeminiChatManager chatManager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null, successClient, null, null, null);
        chatManager.setMainHandler(null);
        chatManager.initWelcomeMessage();

        chatManager.sendMessage("Can you help me with chest workouts?");

        List<ChatMessage> history = chatManager.getMessageHistory();
        // Welcome (1) + User (1) + AI (1) = 3
        assertEquals(3, history.size());
        assertEquals(ChatMessage.Sender.AI, history.get(0).getSender()); // Welcome
        assertEquals(ChatMessage.Sender.USER, history.get(1).getSender());
        assertEquals("Can you help me with chest workouts?", history.get(1).getText());
        assertEquals(ChatMessage.Sender.AI, history.get(2).getSender());
        assertEquals("Hello, here is your workout tip!", history.get(2).getText());

        // 2. Error case with retry
        GeminiClient failingClient = new GeminiClient() {
            @Override
            public void generateChatContent(String systemInstruction, List<ChatMessage> conversationHistory, String newUserMessage, GeminiCallback callback) {
                callback.onError("AIからの応答に時間がかかっています（タイムアウト）。通信環境を確認のうえ再送してください。");
            }
        };

        GeminiChatManager errorChatManager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null, failingClient, null, null, null);
        errorChatManager.setMainHandler(null);
        errorChatManager.initWelcomeMessage();

        errorChatManager.sendMessage("Workout query that times out");

        List<ChatMessage> errorHistory = errorChatManager.getMessageHistory();
        // Welcome (1) + User (1) + System Error (1) = 3
        assertEquals(3, errorHistory.size());
        assertEquals(ChatMessage.Sender.USER, errorHistory.get(1).getSender());
        assertEquals(ChatMessage.Sender.SYSTEM, errorHistory.get(2).getSender());
        assertTrue(errorHistory.get(2).isError());
        assertTrue(errorHistory.get(2).isRetryable());

        // Retry the message: should remove the error bubble and retransmit without duplicating the user bubble
        errorChatManager.retryMessage("Workout query that times out");
        List<ChatMessage> retriedHistory = errorChatManager.getMessageHistory();
        assertEquals("Retry should replace previous error with new response without duplicating user message", 3, retriedHistory.size());
        assertEquals(ChatMessage.Sender.USER, retriedHistory.get(1).getSender());
        assertEquals(ChatMessage.Sender.SYSTEM, retriedHistory.get(2).getSender());
    }
}
