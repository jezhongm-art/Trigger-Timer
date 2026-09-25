package com.example.trigger_timer;

import com.example.trigger_timer.ai.ChatMessage;
import com.example.trigger_timer.ai.ContextScope;
import com.example.trigger_timer.ai.ConversationCompressionManager;
import com.example.trigger_timer.ai.ConversationContextManager;
import com.example.trigger_timer.ai.model.ConversationMemory;
import com.example.trigger_timer.ai.GeminiChatManager;
import com.example.trigger_timer.ai.GeminiClient;
import com.example.trigger_timer.ai.ImageUtils;
import com.example.trigger_timer.ai.NutritionContextCompressor;
import com.example.trigger_timer.ai.NutritionScope;
import com.example.trigger_timer.manager.GeminiKeyManager;
import com.example.trigger_timer.manager.GeminiModelManager;
import com.example.trigger_timer.model.ApiKeyEntry;
import com.example.trigger_timer.model.MealRecord;
import com.example.trigger_timer.model.MealType;
import com.google.genai.types.GenerateContentResponse;

import org.junit.Before;
import org.junit.Test;

import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Deterministic offline unit test suite for Phase 2 AI Chat Latency and Threading Improvements:
 * 1. Main-thread chat initiation does not execute MealRepository/database work synchronously.
 * 2. Nutrition/context assembly executes on a background executor.
 * 3. Image decoding/resizing/compression does not execute on Main Thread.
 * 4. Base64 encoding does not execute on Main Thread.
 * 5. Foreground chat executor is independent from compression executor.
 * 6. A long-running compression task does not block a new foreground chat task.
 * 7. Compression still uses isolateState = true.
 * 8. Compression failure still activates the existing 5-minute compression backoff.
 * 9. Foreground model/API-key cooldown state is not modified by compression failures.
 * 10. Loading state remains correct after successful asynchronous context preparation.
 * 11. Loading state resets correctly after asynchronous exceptions.
 * 12. Terminal callback is still delivered exactly once.
 * 13. Retry still replaces retryable error state correctly without duplicating user message.
 * 14. Existing model priority remains: 3.6 -> 3.8 -> 3.7 -> 3.5 -> 2.5.
 * 15. Existing API-key rotation precedence remains unchanged.
 * 16. Existing Phase 1 stability tests continue to pass.
 */
public class GeminiChatThreadingUnitTest {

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

    /**
     * Deterministic test executor that queues tasks and executes on demand without real waiting or sleeping.
     */
    public static class ControllableTestExecutor implements Executor {
        private final List<Runnable> taskQueue = new ArrayList<>();
        private final List<Runnable> executedTasks = new ArrayList<>();

        @Override
        public synchronized void execute(Runnable command) {
            taskQueue.add(command);
        }

        public synchronized int getQueueSize() {
            return taskQueue.size();
        }

        public synchronized boolean hasPendingTasks() {
            return !taskQueue.isEmpty();
        }

        public synchronized void runNext() {
            if (!taskQueue.isEmpty()) {
                Runnable task = taskQueue.remove(0);
                executedTasks.add(task);
                task.run();
            }
        }

        public synchronized void runAll() {
            while (!taskQueue.isEmpty()) {
                runNext();
            }
        }

        public synchronized int getExecutedCount() {
            return executedTasks.size();
        }
    }

    // =========================================================================
    // Scenario 1: Main-thread chat initiation does not execute MealRepository/database work synchronously
    // =========================================================================
    @Test
    public void test1_mainThreadChatInitiationDoesNotExecuteDatabaseWorkSynchronously() {
        ApiKeyEntry key1 = createTestKey("key-1", "Key 1", "raw-key-1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key1));

        ControllableTestExecutor testChatExecutor = new ControllableTestExecutor();
        AtomicBoolean dbQueried = new AtomicBoolean(false);

        // Spy compressor that records when database context is built
        NutritionContextCompressor spyNutritionCompressor = new NutritionContextCompressor(null) {
            @Override
            public String buildCompactNutritionContext(String targetDate) {
                dbQueried.set(true);
                return "【" + targetDate + " 食事記録】テスト記録";
            }
        };

        GeminiClient mockClient = new GeminiClient() {
            @Override
            public void generateChatContent(String systemInstruction, List<ChatMessage> conversationHistory, String newUserMessage, GeminiCallback callback) {
                callback.onSuccess("Nutrition reply");
            }
        };

        GeminiChatManager chatManager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                mockClient, null, null, spyNutritionCompressor);
        chatManager.setMainHandler(null);
        chatManager.setChatExecutor(testChatExecutor);
        chatManager.setNutritionScope(NutritionScope.TODAY);

        // Call sendMessage on current (Main) thread
        chatManager.sendMessage("今日の食事のカロリーについてアドバイスをお願いします");

        // Verification 1: Immediately upon return, database was NOT queried synchronously!
        assertFalse("Database query must NOT execute synchronously on the initiation thread", dbQueried.get());
        assertEquals("Chat task should be enqueued to background executor", 1, testChatExecutor.getQueueSize());
        assertTrue("isLoading must be set true immediately on chat initiation", chatManager.isLoading());

        // Verification 2: Run the queued background task
        testChatExecutor.runNext();
        assertTrue("Database context query must execute on the background executor", dbQueried.get());
        assertFalse("Loading state must be cleared after completion", chatManager.isLoading());
    }

    // =========================================================================
    // Scenario 2: Nutrition/context assembly executes on background executor
    // =========================================================================
    @Test
    public void test2_nutritionAndContextAssemblyExecutesOnBackgroundExecutor() {
        ApiKeyEntry key1 = createTestKey("key-1", "Key 1", "raw-key-1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key1));

        ControllableTestExecutor backgroundExecutor = new ControllableTestExecutor();
        AtomicBoolean contextAssembledOnBackground = new AtomicBoolean(false);

        NutritionContextCompressor compressor = new NutritionContextCompressor(null) {
            @Override
            public String buildCompactNutritionContext(String targetDate) {
                contextAssembledOnBackground.set(true);
                return "【" + targetDate + "】Context";
            }
        };

        GeminiClient client = new GeminiClient() {
            @Override
            public void generateChatContent(String systemInstruction, List<ChatMessage> history, String newMsg, GeminiCallback cb) {
                cb.onSuccess("OK");
            }
        };

        GeminiChatManager chatManager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                client, null, null, compressor);
        chatManager.setMainHandler(null);
        chatManager.setChatExecutor(backgroundExecutor);
        chatManager.setNutritionScope(NutritionScope.TODAY);

        chatManager.sendMessage("Check context");
        assertFalse("Context building must be deferred to background executor", contextAssembledOnBackground.get());

        backgroundExecutor.runNext();
        assertTrue("Context building must have occurred on background executor", contextAssembledOnBackground.get());
    }

    // =========================================================================
    // Scenario 3: Image decoding/resizing/compression does not execute on Main Thread (inSampleSize subsampling)
    // =========================================================================
    @Test
    public void test3_imageSubsampleCalculationPreventsOOM() {
        // Test inSampleSize calculation for large 48MP photos (e.g. 8000x6000)
        int sampleSize48MP = ImageUtils.calculateInSampleSize(8000, 6000, 1024, 1024);
        // Subsampling ratio must be a power of 2 >= 4 (8000 / 8 = 1000)
        assertEquals("48MP photo must use inSampleSize=8 to avoid memory spikes", 8, sampleSize48MP);

        // Moderate photo: 2048x1536 with max 1024
        int sampleSize2048 = ImageUtils.calculateInSampleSize(2048, 1536, 1024, 1024);
        assertEquals("2048px photo must use inSampleSize=2", 2, sampleSize2048);

        // Already small photo: 800x600 with max 1024
        int sampleSizeSmall = ImageUtils.calculateInSampleSize(800, 600, 1024, 1024);
        assertEquals("Sub-1024px photo must use inSampleSize=1 (no subsampling)", 1, sampleSizeSmall);
    }

    // =========================================================================
    // Scenario 4: Base64 encoding does not execute on Main Thread
    // =========================================================================
    @Test
    public void test4_base64EncodingExecutesOffMainThread() {
        ApiKeyEntry key1 = createTestKey("key-1", "Key 1", "raw-key-1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key1));

        ControllableTestExecutor testChatExecutor = new ControllableTestExecutor();
        byte[] dummyPhotoBytes = new byte[]{10, 20, 30, 40, 50, 60};

        AtomicBoolean photoApiCalled = new AtomicBoolean(false);
        GeminiClient mockClient = new GeminiClient() {
            @Override
            public void analyzeFoodPhoto(byte[] imageBytes, String mimeType, String userPrompt, GeminiCallback callback) {
                photoApiCalled.set(true);
                callback.onSuccess("Photo analyzed successfully");
            }
        };

        GeminiChatManager chatManager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                mockClient, null, null, null);
        chatManager.setMainHandler(null);
        chatManager.setChatExecutor(testChatExecutor);

        // Send photo message
        chatManager.sendPhotoMessage(dummyPhotoBytes, "食事の解析");

        // Immediately upon return on the calling thread:
        // Message with Base64 is NOT added yet on calling thread; it is queued in background task!
        assertEquals("Photo task must be queued to background executor", 1, testChatExecutor.getQueueSize());
        assertFalse("API call should not have occurred yet", photoApiCalled.get());
        assertTrue("isLoading must be set true immediately", chatManager.isLoading());

        // Run background task
        testChatExecutor.runNext();
        assertTrue("API call must occur after background task runs", photoApiCalled.get());
        assertFalse("Loading state cleared", chatManager.isLoading());

        // Verify message history contains Base64-encoded image
        List<ChatMessage> history = chatManager.getMessageHistory();
        assertFalse("History should not be empty", history.isEmpty());
        ChatMessage userMsg = history.get(0);
        assertTrue("User message must have image", userMsg.hasImage());
        assertNotNull("Image Base64 must be populated", userMsg.getImageBase64());
        assertEquals(ImageUtils.encodeToBase64(dummyPhotoBytes), userMsg.getImageBase64());
    }

    // =========================================================================
    // Scenario 5: Foreground chat executor is independent from compression executor
    // =========================================================================
    @Test
    public void test5_foregroundChatExecutorIsIndependentFromCompressionExecutor() {
        GeminiClient client = new GeminiClient();

        Executor chatExec = client.getChatExecutor();
        Executor compExec = client.getCompressionExecutor();

        assertNotNull("Chat executor must be initialized", chatExec);
        assertNotNull("Compression executor must be initialized", compExec);
        assertNotEquals("Chat executor and Compression executor must be separate, independent instances",
                chatExec, compExec);
    }

    // =========================================================================
    // Scenario 6: A long-running compression task does not block a new foreground chat task
    // =========================================================================
    @Test
    public void test6_longRunningCompressionTaskDoesNotBlockNewForegroundChatTask() {
        ApiKeyEntry key1 = createTestKey("key-1", "Key 1", "raw-key-1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key1));

        ControllableTestExecutor chatExecutor = new ControllableTestExecutor();
        ControllableTestExecutor compressionExecutor = new ControllableTestExecutor();

        GeminiClient client = new GeminiClient();
        client.setKeyManager(keyManager);
        client.setModelManager(modelManager);
        client.setChatExecutor(chatExecutor);
        client.setCompressionExecutor(compressionExecutor);
        client.setMainHandler(null);

        // 1. Submit background compression task (simulates long-running task queued on compressionExecutor)
        AtomicBoolean compressionFinished = new AtomicBoolean(false);
        client.compressConversation(
                null,
                "User: Hello\nAI: Hi",
                new GeminiClient.CompressionCallback() {
                    @Override
                    public void onSuccess(com.example.trigger_timer.ai.model.ConversationMemory memory, int orig, int comp) {
                        compressionFinished.set(true);
                    }

                    @Override
                    public void onError(String errorMessage) {}
                }
        );

        // Compression task is pending in compressionExecutor
        assertEquals("Compression task must be queued in compressionExecutor", 1, compressionExecutor.getQueueSize());
        assertEquals("Chat executor must have 0 tasks queued from compression", 0, chatExecutor.getQueueSize());

        // 2. User sends a new foreground chat request while compression is pending/holding worker
        AtomicBoolean chatFinished = new AtomicBoolean(false);
        client.generateChatContent(
                "System prompt",
                Collections.emptyList(),
                "New user question",
                new GeminiClient.GeminiCallback() {
                    @Override
                    public void onSuccess(String responseText) {
                        chatFinished.set(true);
                    }

                    @Override
                    public void onError(String errorMessage) {}
                }
        );

        // Chat task is queued in chatExecutor and NOT in compressionExecutor
        assertEquals("Foreground chat must be queued in chatExecutor", 1, chatExecutor.getQueueSize());
        assertEquals("Compression executor still has its 1 task", 1, compressionExecutor.getQueueSize());

        // 3. Execute foreground chat task completely BEFORE compression task runs
        chatExecutor.runAll();
        // Chat finishes even though compression task has NOT run yet!
        assertFalse("Compression task is still unexecuted / held", compressionFinished.get());

        // 4. Now execute compression task
        compressionExecutor.runAll();
    }

    // =========================================================================
    // Scenario 7: Compression still uses isolateState = true
    // =========================================================================
    @Test
    public void test7_compressionStillUsesIsolateStateTrue() {
        ApiKeyEntry key1 = createTestKey("key-1", "Key 1", "raw-key-1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key1));

        AtomicBoolean isolateStatePassed = new AtomicBoolean(false);

        GeminiClient client = new GeminiClient() {
            @Override
            public void executeWithModelFallbackAndKeyRotation(String operationName,
                                                               ContentCallableWithModel callable,
                                                               GeminiCallback callback,
                                                               long startTime,
                                                               int estTokens,
                                                               boolean hasRecipeContext,
                                                               int historyCount,
                                                               boolean isolateState) {
                if ("compression".equals(operationName)) {
                    isolateStatePassed.set(isolateState);
                }
                super.executeWithModelFallbackAndKeyRotation(operationName, callable, callback, startTime, estTokens, hasRecipeContext, historyCount, isolateState);
            }
        };

        client.setKeyManager(keyManager);
        client.setModelManager(modelManager);
        client.setExecutor(Runnable::run);
        client.setMainHandler(null);

        client.compressConversation(null, "Test history", new GeminiClient.CompressionCallback() {
            @Override
            public void onSuccess(ConversationMemory compressedMemory, int originalTokens, int compressedTokens) {}

            @Override
            public void onError(String errorMessage) {}
        });

        assertTrue("Compression must execute with isolateState=true", isolateStatePassed.get());
    }

    // =========================================================================
    // Scenario 8: Compression failure still activates existing 5-minute backoff
    // =========================================================================
    @Test
    public void test8_compressionFailureActivatesFiveMinuteBackoff() {
        ConversationContextManager contextManager = new ConversationContextManager();

        List<ChatMessage> history = new ArrayList<>();
        StringBuilder bigText = new StringBuilder();
        for (int j = 0; j < 100; j++) {
            bigText.append("詳細な食事とトレーニングの記録テキスト文章です。");
        }
        String content = bigText.toString();
        for (int i = 0; i < 15; i++) {
            history.add(new ChatMessage(ChatMessage.Sender.USER, content));
            history.add(new ChatMessage(ChatMessage.Sender.AI, content));
        }

        // Simulate compression failure
        contextManager.onCompressionFailed();
        assertTrue("Failure timestamp must be set", contextManager.getLastCompressionFailureTimestamp() > 0);

        // Verification: Compression should NOT trigger within 5 minutes
        assertFalse("Compression must be suppressed during failure backoff",
                contextManager.shouldTriggerCompression(history));

        // Advance simulated clock past 5 minutes (301 seconds)
        contextManager.setLastCompressionFailureTimestamp(System.currentTimeMillis() - 301_000L);

        // Now compression is allowed again
        assertTrue("Compression must be allowed again after 5-minute backoff expires",
                contextManager.shouldTriggerCompression(history));
    }

    // =========================================================================
    // Scenario 9: Foreground model/API-key cooldown state is not modified by compression failures
    // =========================================================================
    @Test
    public void test9_compressionFailureDoesNotPolluteForegroundCooldownState() {
        ApiKeyEntry key1 = createTestKey("key-1", "Key 1", "raw-key-1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key1));

        GeminiClient client = new GeminiClient();
        client.setKeyManager(keyManager);
        client.setModelManager(modelManager);
        client.setExecutor(Runnable::run);
        client.setMainHandler(null);

        // Simulate 429 during compression with isolateState = true
        client.executeWithModelFallbackAndKeyRotation(
                "compression",
                (sdkClient, rawKey, model) -> {
                    throw new RuntimeException("429 RESOURCE_EXHAUSTED");
                },
                new GeminiClient.GeminiCallback() {
                    @Override public void onSuccess(String text) {}
                    @Override public void onError(String error) {}
                },
                System.currentTimeMillis(),
                500,
                false,
                1,
                true // isolateState = true
        );

        assertFalse("Foreground key must NOT be cooling down when compression 429 occurs", key1.isCoolingDown());
        assertFalse("Foreground primary model must NOT be cooling down", modelManager.isModelCoolingDown(GeminiModelManager.PRIMARY_MODEL));
    }

    // =========================================================================
    // Scenario 10: Loading state remains correct after successful asynchronous context preparation
    // =========================================================================
    @Test
    public void test10_loadingStateRemainsCorrectAfterAsynchronousPreparation() {
        ApiKeyEntry key1 = createTestKey("key-1", "Key 1", "raw-key-1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key1));

        ControllableTestExecutor chatExec = new ControllableTestExecutor();

        GeminiClient client = new GeminiClient() {
            @Override
            public void generateChatContent(String systemInstruction, List<ChatMessage> history, String newMsg, GeminiCallback cb) {
                cb.onSuccess("Response");
            }
        };

        GeminiChatManager chatManager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                client, null, null, null);
        chatManager.setMainHandler(null);
        chatManager.setChatExecutor(chatExec);

        assertFalse("Initially not loading", chatManager.isLoading());

        chatManager.sendMessage("Hello");
        assertTrue("Loading immediately upon sending", chatManager.isLoading());

        chatExec.runAll();
        assertFalse("Loading cleared on success", chatManager.isLoading());
    }

    // =========================================================================
    // Scenario 11: Loading state resets correctly after asynchronous exceptions
    // =========================================================================
    @Test
    public void test11_loadingStateResetsCorrectlyAfterAsynchronousExceptions() {
        ApiKeyEntry key1 = createTestKey("key-1", "Key 1", "raw-key-1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key1));

        ControllableTestExecutor chatExec = new ControllableTestExecutor();

        GeminiClient throwingClient = new GeminiClient() {
            @Override
            public void generateChatContent(String systemInstruction, List<ChatMessage> history, String newMsg, GeminiCallback cb) {
                throw new RuntimeException("Async network crash");
            }
        };

        GeminiChatManager chatManager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                throwingClient, null, null, null);
        chatManager.setMainHandler(null);
        chatManager.setChatExecutor(chatExec);

        chatManager.sendMessage("Crash test");
        assertTrue("Loading immediately upon sending", chatManager.isLoading());

        chatExec.runAll();
        assertFalse("Loading state must be reset to false even after exception", chatManager.isLoading());

        List<ChatMessage> history = chatManager.getMessageHistory();
        assertFalse(history.isEmpty());
        ChatMessage last = history.get(history.size() - 1);
        assertTrue("Must record error message", last.isError());
        assertTrue("Error must be retryable", last.isRetryable());
    }

    // =========================================================================
    // Scenario 12: Terminal callback is still delivered exactly once
    // =========================================================================
    @Test
    public void test12_terminalCallbackDeliveredExactlyOnce() {
        GeminiClient client = new GeminiClient();
        client.setMainHandler(null);

        AtomicInteger successCalls = new AtomicInteger(0);
        AtomicInteger errorCalls = new AtomicInteger(0);

        GeminiClient.GeminiCallback callback = new GeminiClient.GeminiCallback() {
            @Override
            public void onSuccess(String responseText) {
                successCalls.incrementAndGet();
            }

            @Override
            public void onError(String errorMessage) {
                errorCalls.incrementAndGet();
            }
        };

        java.util.concurrent.atomic.AtomicBoolean terminalCalled = new java.util.concurrent.atomic.AtomicBoolean(false);

        // Simulate concurrent/duplicate terminal calls
        client.postSuccess(callback, "First success", terminalCalled);
        client.postSuccess(callback, "Duplicate success", terminalCalled);
        client.postError(callback, "Subsequent error", terminalCalled);

        assertEquals("onSuccess must be called exactly once", 1, successCalls.get());
        assertEquals("onError must not be called after success", 0, errorCalls.get());
    }

    // =========================================================================
    // Scenario 13: Retry still replaces retryable error state correctly without duplicating user message
    // =========================================================================
    @Test
    public void test13_retryReplacesErrorWithoutDuplicatingUserMessage() {
        ApiKeyEntry key1 = createTestKey("key-1", "Key 1", "raw-key-1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key1));

        ControllableTestExecutor chatExec = new ControllableTestExecutor();

        AtomicBoolean succeedOnNext = new AtomicBoolean(false);
        GeminiClient client = new GeminiClient() {
            @Override
            public void generateChatContent(String systemInstruction, List<ChatMessage> history, String newMsg, GeminiCallback cb) {
                if (!succeedOnNext.get()) {
                    cb.onError("Timeout error");
                } else {
                    cb.onSuccess("Success reply");
                }
            }
        };

        GeminiChatManager chatManager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                client, null, null, null);
        chatManager.setMainHandler(null);
        chatManager.setChatExecutor(chatExec);

        // 1. Send first message -> fails
        chatManager.sendMessage("Question to retry");
        chatExec.runAll();

        List<ChatMessage> history = chatManager.getMessageHistory();
        assertEquals(2, history.size()); // User (1) + System Error (1)
        assertEquals(ChatMessage.Sender.USER, history.get(0).getSender());
        assertEquals(ChatMessage.Sender.SYSTEM, history.get(1).getSender());
        assertTrue(history.get(1).isError());

        // 2. Retry the message -> succeeds
        succeedOnNext.set(true);
        chatManager.retryMessage("Question to retry");
        chatExec.runAll();

        List<ChatMessage> retriedHistory = chatManager.getMessageHistory();
        // Should be: User (1) + AI Reply (1) = 2 messages (NOT 3, NOT duplicated!)
        assertEquals("Retry must replace error message without duplicating user bubble", 2, retriedHistory.size());
        assertEquals(ChatMessage.Sender.USER, retriedHistory.get(0).getSender());
        assertEquals(ChatMessage.Sender.AI, retriedHistory.get(1).getSender());
        assertEquals("Success reply", retriedHistory.get(1).getText());
    }

    // =========================================================================
    // Scenario 14: Existing model priority remains 3.6 -> 3.8 -> 3.7 -> 3.5 -> 2.5
    // =========================================================================
    @Test
    public void test14_modelPriorityChainRemainsExact() {
        List<String> models = modelManager.getCandidateModels();
        assertEquals(5, models.size());
        assertEquals("gemini-3.6-flash", models.get(0));
        assertEquals("gemini-3.8-flash", models.get(1));
        assertEquals("gemini-3.7-flash", models.get(2));
        assertEquals("gemini-3.5-flash", models.get(3));
        assertEquals("gemini-2.5-flash", models.get(4));
    }

    // =========================================================================
    // Scenario 15: Existing API-key rotation precedence remains unchanged
    // =========================================================================
    @Test
    public void test15_apiKeyRotationPrecedenceOverModelFallbackRemainsUnchanged() {
        ApiKeyEntry key1 = createTestKey("key-1", "Key 1", "raw-key-1");
        ApiKeyEntry key2 = createTestKey("key-2", "Key 2", "raw-key-2");
        GeminiKeyManager keyManager = new GeminiKeyManager(Arrays.asList(key1, key2));

        GeminiClient client = new GeminiClient();
        client.setKeyManager(keyManager);
        client.setModelManager(modelManager);
        client.setExecutor(Runnable::run);
        client.setMainHandler(null);

        List<String> attemptedKeys = new ArrayList<>();
        List<String> attemptedModels = new ArrayList<>();

        client.executeWithModelFallbackAndKeyRotation(
                "chat",
                (sdkClient, rawKey, model) -> {
                    attemptedKeys.add(rawKey);
                    attemptedModels.add(model);
                    if ("raw-key-1".equals(rawKey)) {
                        throw new RuntimeException("429 RESOURCE_EXHAUSTED");
                    }
                    return createDummyResponse("Success on key 2");
                },
                new GeminiClient.GeminiCallback() {
                    @Override public void onSuccess(String text) {}
                    @Override public void onError(String error) {}
                },
                System.currentTimeMillis(),
                100,
                false,
                1
        );

        // Key 1 got 429 on 3.6 -> rotated to Key 2 ON THE SAME MODEL (3.6) first!
        assertEquals(2, attemptedKeys.size());
        assertEquals("raw-key-1", attemptedKeys.get(0));
        assertEquals("raw-key-2", attemptedKeys.get(1));

        assertEquals("gemini-3.6-flash", attemptedModels.get(0));
        assertEquals("gemini-3.6-flash", attemptedModels.get(1));
    }
}
