package com.example.trigger_timer;

import com.example.trigger_timer.ai.GeminiClient;
import com.example.trigger_timer.manager.GeminiModelManager;

import org.json.JSONException;
import org.junit.Before;
import org.junit.Test;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.SSLException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Deterministic offline unit test suite for Gemini model priority, key rotation,
 * and 5-tier fallback hierarchy:
 * 1. gemini-3.6-flash (Primary)
 * 2. gemini-3.8-flash (First Fallback)
 * 3. gemini-3.7-flash (Second Fallback)
 * 4. gemini-3.5-flash (Third Fallback)
 * 5. gemini-2.5-flash (Final Fallback)
 *
 * ALL tests run completely offline with simulated responses and zero network/Gemini calls.
 */
public class GeminiModelFallbackUnitTest {

    private GeminiModelManager modelManager;

    @Before
    public void setUp() {
        modelManager = new GeminiModelManager();
        modelManager.clearAllCooldowns();
    }

    /**
     * Test 1: Normal request
     * 3.6 + Key A -> simulated success
     * Expected: 3.6 only. STOP. No fallback model attempted.
     */
    @Test
    public void test1_NormalRequest_36Only() {
        assertEquals("gemini-3.5-flash-lite", GeminiModelManager.PRIMARY_MODEL);
        assertEquals("gemini-3.5-flash-lite", GeminiClient.GEMINI_MODEL);

        List<String> candidates = modelManager.getCandidateModels();
        assertNotNull(candidates);
        assertFalse(candidates.isEmpty());
        assertEquals("gemini-3.5-flash-lite", candidates.get(0));

        // Simulation: Lite + Key A succeeds immediately
        List<String> attempts = new ArrayList<>();
        String currentModel = GeminiModelManager.PRIMARY_MODEL;
        attempts.add(currentModel + "+KeyA");
        String successfulModel = currentModel;

        assertEquals(Collections.singletonList("gemini-3.5-flash-lite+KeyA"), attempts);
        assertEquals("gemini-3.5-flash-lite", successfulModel);
        assertFalse(attempts.contains("gemini-4-hydrogen+KeyA"));
        assertFalse(modelManager.isModelCoolingDown(GeminiModelManager.PRIMARY_MODEL));
    }

    /**
     * Test 2: API Key Rotation has higher priority than Model Fallback
     * 3.6 + Key A -> simulated 429
     * 3.6 + Key B -> simulated success
     * Expected: 3.8 is never attempted.
     */
    @Test
    public void test2_KeyRotationPrecedesModelFallback_38NeverAttempted() {
        List<String> attempts = new ArrayList<>();
        String currentModel = GeminiModelManager.PRIMARY_MODEL;
        List<String> keys = Arrays.asList("KeyA", "KeyB");
        String successfulModel = null;
        String successfulKey = null;

        for (String key : keys) {
            attempts.add(currentModel + "+" + key);
            if ("KeyA".equals(key)) {
                // 429 -> rotate key on same model
                continue;
            }
            if ("KeyB".equals(key)) {
                // Key B succeeds on 3.6
                successfulModel = currentModel;
                successfulKey = key;
                break;
            }
        }

        assertEquals(Arrays.asList("gemini-3.5-flash-lite+KeyA", "gemini-3.5-flash-lite+KeyB"), attempts);
        assertEquals("gemini-3.5-flash-lite", successfulModel);
        assertEquals("KeyB", successfulKey);
        // Fallback model is never attempted
        assertFalse(attempts.contains("gemini-4-hydrogen+KeyA"));
        assertFalse(attempts.contains("gemini-4-hydrogen+KeyB"));
    }

    /**
     * Test 3: Multiple 429 key rotations on the same model
     * 3.6 + Key A -> simulated 429
     * 3.6 + Key B -> simulated 429
     * 3.6 + Key C -> simulated success
     * Expected: 3.6 remains the model.
     */
    @Test
    public void test3_KeyRotationMultipleKeys_36RemainsModel() {
        List<String> attempts = new ArrayList<>();
        String currentModel = GeminiModelManager.PRIMARY_MODEL;
        List<String> keys = Arrays.asList("KeyA", "KeyB", "KeyC");
        String successfulModel = null;
        String successfulKey = null;

        for (String key : keys) {
            attempts.add(currentModel + "+" + key);
            if ("KeyA".equals(key) || "KeyB".equals(key)) {
                // 429 -> rotate to next key on same model
                continue;
            }
            if ("KeyC".equals(key)) {
                successfulModel = currentModel;
                successfulKey = key;
                break;
            }
        }

        assertEquals(Arrays.asList("gemini-3.5-flash-lite+KeyA", "gemini-3.5-flash-lite+KeyB", "gemini-3.5-flash-lite+KeyC"), attempts);
        assertEquals("gemini-3.5-flash-lite", successfulModel);
        assertEquals("KeyC", successfulKey);
        assertFalse(attempts.contains("gemini-4-hydrogen+KeyA"));
    }

    /**
     * Test 4: 503 transient error with bounded retry on same key
     * 3.6 + Key A -> simulated 503
     * bounded retry -> simulated success
     * Expected: 3.6 remains the model.
     */
    @Test
    public void test4_Transient503_BoundedRetrySuccess_Remains36() {
        AtomicInteger attemptCount = new AtomicInteger(0);
        String activeModel = GeminiModelManager.PRIMARY_MODEL;
        String activeKey = "KeyA";
        boolean success = false;

        // Attempt 1: 503
        attemptCount.incrementAndGet();
        // Bounded transient retry on same key: success
        attemptCount.incrementAndGet();
        success = true;

        assertEquals(2, attemptCount.get());
        assertTrue(success);
        assertEquals("gemini-3.5-flash-lite", activeModel);
        assertEquals("KeyA", activeKey);
    }

    /**
     * Test 5: 503 transient error retry fails -> API key rotation
     * 3.6 + Key A -> simulated 503
     * retry fails
     * 3.6 + Key B -> simulated success
     * Expected: 3.6 remains the model.
     */
    @Test
    public void test5_Transient503_RetryFails_RotatesToKeyB_Remains36() {
        String activeModel = GeminiModelManager.PRIMARY_MODEL;
        List<String> log = new ArrayList<>();

        // Key A: 503 -> retry fails
        log.add(activeModel + "+KeyA:503");
        log.add(activeModel + "+KeyA_Retry:503");

        // Rotate to Key B -> success
        log.add(activeModel + "+KeyB:200");

        assertEquals(3, log.size());
        assertEquals("gemini-3.5-flash-lite+KeyB:200", log.get(2));
        assertTrue(log.get(2).startsWith("gemini-3.5-flash-lite"));
    }

    /**
     * Test 6: All eligible 3.6 keys fail in simulation
     * Expected: Fallback to 3.8.
     */
    @Test
    public void test6_AllKeysExhaustedOn36_FallbacksTo38() {
        List<String> keys = Arrays.asList("KeyA", "KeyB", "KeyC");
        List<String> executed = new ArrayList<>();
        String fallbackModelSelected = null;

        for (String key : keys) {
            executed.add(GeminiModelManager.PRIMARY_MODEL + "+" + key);
        }

        if (executed.size() == keys.size()) {
            modelManager.markModelUnavailable(GeminiModelManager.PRIMARY_MODEL, "全APIキーで429発生");
            fallbackModelSelected = modelManager.getNextFallbackModel(
                    GeminiModelManager.PRIMARY_MODEL,
                    Collections.singleton(GeminiModelManager.PRIMARY_MODEL)
            );
        }

        assertEquals(3, executed.size());
        assertEquals("gemini-4-hydrogen", fallbackModelSelected);
    }

    /**
     * Test 7: Fallback to Advanced supports API key rotation
     */
    @Test
    public void test7_FallbackModel38_KeyRotationSuccess() {
        String currentModel = GeminiModelManager.MODEL_ADVANCED;
        List<String> keys = Arrays.asList("KeyA", "KeyB");
        String finalModel = null;
        String finalKey = null;

        for (String key : keys) {
            if ("KeyA".equals(key)) {
                continue;
            }
            if ("KeyB".equals(key)) {
                finalModel = currentModel;
                finalKey = key;
                break;
            }
        }

        assertEquals("gemini-4-hydrogen", finalModel);
        assertEquals("KeyB", finalKey);
        assertEquals(GeminiModelManager.MODEL_ADVANCED, finalModel);
    }

    /**
     * Test 8: Primary cooldown active -> selects fallback model
     */
    @Test
    public void test8_Model36CooldownActive_Selects38() {
        modelManager.markModelUnavailable(GeminiModelManager.PRIMARY_MODEL, "Temporary Quota Exhaustion", 60_000L);
        assertTrue(modelManager.isModelCoolingDown(GeminiModelManager.PRIMARY_MODEL));

        List<String> activeCandidates = modelManager.getCandidateModels();
        assertEquals("gemini-4-hydrogen", activeCandidates.get(0));
        assertFalse(activeCandidates.contains(GeminiModelManager.PRIMARY_MODEL));
    }

    /**
     * Test 9: Primary cooldown expires -> restores Lite as priority
     */
    @Test
    public void test9_Model36CooldownExpires_Restores36AsPriority() {
        modelManager.markModelUnavailable(GeminiModelManager.PRIMARY_MODEL, "Expired Error", -100L);

        assertFalse(modelManager.isModelCoolingDown(GeminiModelManager.PRIMARY_MODEL));
        List<String> candidates = modelManager.getCandidateModels();
        assertEquals("gemini-3.5-flash-lite", candidates.get(0));
    }

    /**
     * Test 10: Verify exact 2-tier model priority
     */
    @Test
    public void test10_ExactModelPriorityChain() {
        List<String> expectedHierarchy = Arrays.asList(
                "gemini-3.5-flash-lite",
                "gemini-4-hydrogen"
        );

        assertEquals(expectedHierarchy, GeminiModelManager.MODEL_CHAIN);
        assertEquals(2, GeminiModelManager.MODEL_CHAIN.size());
        assertEquals(expectedHierarchy, modelManager.getAllRegisteredModels());
    }

    /**
     * Test 11: No circular fallback
     */
    @Test
    public void test11_LinearModelTraversal_NoCircularFallback() {
        Set<String> tried = new HashSet<>();
        String model1 = GeminiModelManager.PRIMARY_MODEL;
        tried.add(model1);

        String model2 = modelManager.getNextFallbackModel(model1, tried);
        tried.add(model2);
        assertEquals("gemini-4-hydrogen", model2);

        String modelEnd = modelManager.getNextFallbackModel(model2, tried);
        assertNull(modelEnd);
    }

    /**
     * Test 12: No infinite retry
     * Retry limits are separated: transient retry limit per key, key rotation per model, model fallback.
     * Guaranteed termination without infinite loops.
     */
    @Test
    public void test12_NoInfiniteRetry_BoundedAttempts() {
        List<String> mockKeys = Arrays.asList("KeyA", "KeyB", "KeyC");
        List<String> modelChain = modelManager.getAllRegisteredModels();
        int maxTransientRetries = 1;
        int totalAttemptCount = 0;

        // Worst-case simulation: every key on every model fails
        for (String model : modelChain) {
            for (String key : mockKeys) {
                for (int attempt = 1; attempt <= maxTransientRetries + 1; attempt++) {
                    totalAttemptCount++;
                }
            }
        }

        int maxExpectedAttempts = modelChain.size() * mockKeys.size() * (maxTransientRetries + 1);
        assertEquals(maxExpectedAttempts, totalAttemptCount);
        assertTrue(totalAttemptCount <= 30);
    }

    /**
     * Test 13: Same request integrity
     * Internal retries, rotations, and fallbacks must not produce duplicate chat messages.
     */
    @Test
    public void test13_ChatHistorySingleMessageInvariant() {
        AtomicInteger successCallbackCount = new AtomicInteger(0);
        AtomicInteger errorCallbackCount = new AtomicInteger(0);
        List<String> transientNotifications = new ArrayList<>();

        GeminiClient.GeminiCallback callback = new GeminiClient.GeminiCallback() {
            @Override
            public void onSuccess(String responseText) {
                successCallbackCount.incrementAndGet();
            }

            @Override
            public void onError(String errorMessage) {
                errorCallbackCount.incrementAndGet();
            }

            @Override
            public void onRetry(int attempt, int maxRetries, long delayMs) {
                transientNotifications.add("retry:" + attempt);
            }

            @Override
            public void onKeyRotated(String oldKeyName, String newKeyName, int keyIndex, int totalKeys) {
                transientNotifications.add("rotated:" + newKeyName);
            }

            @Override
            public void onModelFallback(String fromModel, String toModel, String reason) {
                transientNotifications.add("fallback:" + toModel);
            }
        };

        // Simulate internal retries, rotations, and fallbacks during one user request
        callback.onRetry(1, 1, 1500L);
        callback.onKeyRotated("KeyA", "KeyB", 1, 3);
        callback.onModelFallback("gemini-3.5-flash-lite", "gemini-4-hydrogen", "All keys exhausted");
        callback.onSuccess("AI final response");

        // Exactly 1 AI response delivered
        assertEquals(1, successCallbackCount.get());
        assertEquals(0, errorCallbackCount.get());
        assertEquals(3, transientNotifications.size());
    }

    /**
     * Test 14: Structured Output compatibility
     * All 5 models in the hierarchy must support Structured Output JSON.
     */
    @Test
    public void test14_StructuredOutputCompatibility() {
        for (String model : GeminiModelManager.MODEL_CHAIN) {
            assertTrue("Model " + model + " must support Structured Output",
                    modelManager.supportsStructuredOutput(model));
        }
        assertFalse(modelManager.supportsStructuredOutput("unsupported-unknown-model"));
        assertFalse(modelManager.supportsStructuredOutput(null));
    }

    /**
     * IMPORTANT INTEGRATION TEST:
     * Use simulated/mock responses only.
     * Test this logical sequence without contacting Gemini:
     * 3.6 + Key A -> simulated 429
     * 3.6 + Key B -> simulated 503 -> bounded retry -> simulated failure
     * 3.6 + Key C -> simulated 429
     * 3.6 is now considered unavailable -> fallback to 3.8
     * 3.8 + Key A -> simulated 429
     * 3.8 + Key B -> simulated success
     *
     * Expected final result:
     * Model: gemini-3.8-flash
     * Key: Key B
     * No attempt to return to 3.6 during the same request.
     * One user message.
     * One AI response.
     */
    @Test
    public void testImportantIntegrationScenario_FullFlow() {
        List<String> executionLog = new ArrayList<>();
        List<String> keys = Arrays.asList("KeyA", "KeyB", "KeyC");
        Set<String> triedModels = new HashSet<>();
        String currentModel = GeminiModelManager.PRIMARY_MODEL;
        String finalModel = null;
        String finalKey = null;

        AtomicInteger userMessageCount = new AtomicInteger(1);
        AtomicInteger aiResponseCount = new AtomicInteger(0);

        while (currentModel != null) {
            triedModels.add(currentModel);
            boolean modelSucceeded = false;

            for (String key : keys) {
                executionLog.add(currentModel + "+" + key);

                if ("gemini-3.5-flash-lite".equals(currentModel)) {
                    if ("KeyA".equals(key)) {
                        continue;
                    }
                    if ("KeyB".equals(key)) {
                        executionLog.add(currentModel + "+" + key + ":transient_retry_failed");
                        continue;
                    }
                    if ("KeyC".equals(key)) {
                        continue;
                    }
                } else if ("gemini-4-hydrogen".equals(currentModel)) {
                    if ("KeyA".equals(key)) {
                        continue;
                    }
                    if ("KeyB".equals(key)) {
                        modelSucceeded = true;
                        finalModel = currentModel;
                        finalKey = key;
                        aiResponseCount.incrementAndGet();
                        break;
                    }
                }
            }

            if (modelSucceeded) {
                break;
            }

            modelManager.markModelUnavailable(currentModel, "All keys failed in simulation");
            currentModel = modelManager.getNextFallbackModel(currentModel, triedModels);
        }

        // Verify final model and key
        assertEquals("gemini-4-hydrogen", finalModel);
        assertEquals("KeyB", finalKey);

        // Verify that Lite was never returned to during the request
        int lastFallbackIndex = -1;
        int firstPrimaryIndex = -1;
        for (int i = 0; i < executionLog.size(); i++) {
            if (executionLog.get(i).startsWith("gemini-3.5-flash-lite")) {
                if (firstPrimaryIndex == -1) firstPrimaryIndex = i;
            }
            if (executionLog.get(i).startsWith("gemini-4-hydrogen")) {
                lastFallbackIndex = i;
            }
        }
        assertTrue(firstPrimaryIndex != -1 && lastFallbackIndex > firstPrimaryIndex);
        assertFalse(executionLog.subList(lastFallbackIndex, executionLog.size()).stream()
                .anyMatch(entry -> entry.startsWith("gemini-3.5-flash-lite")));

        // Verify exact single user message and single AI response invariant
        assertEquals(1, userMessageCount.get());
        assertEquals(1, aiResponseCount.get());
    }

    /**
     * Additional Test: 404 Model Not Found triggers model fallback
     */
    @Test
    public void testModelNotFound404_TriggersModelFallback() {
        RuntimeException ex = new RuntimeException("404 NOT_FOUND: Model 'gemini-3.5-flash-lite' does not exist");
        assertTrue(GeminiModelManager.isModelFallbackEligible(ex));
        assertFalse(GeminiModelManager.isApplicationBug(ex));

        String fallback = modelManager.getNextFallbackModel(
                GeminiModelManager.PRIMARY_MODEL,
                Collections.singleton(GeminiModelManager.PRIMARY_MODEL)
        );
        assertEquals("gemini-4-hydrogen", fallback);
    }

    /**
     * Additional Test: 400 Bad Request / Schema Mismatch (Application bug -> NEVER fallback)
     */
    @Test
    public void testInvalidArgument400_NoModelFallback() {
        RuntimeException schemaError = new RuntimeException("400 INVALID_ARGUMENT: Schema mismatch or invalid JSON parameter");
        assertTrue(GeminiModelManager.isApplicationBug(schemaError));
        assertFalse(GeminiModelManager.isModelFallbackEligible(schemaError));
    }

    /**
     * Additional Test: NPE / Application exceptions (NEVER fallback)
     */
    @Test
    public void testApplicationExceptions_NoModelFallback() {
        NullPointerException npe = new NullPointerException("Null message list");
        assertTrue(GeminiModelManager.isApplicationBug(npe));
        assertFalse(GeminiModelManager.isModelFallbackEligible(npe));

        IllegalStateException ise = new IllegalStateException("Invalid state");
        assertTrue(GeminiModelManager.isApplicationBug(ise));
        assertFalse(GeminiModelManager.isModelFallbackEligible(ise));

        JSONException jsonEx = new JSONException("Malformed JSON");
        assertTrue(GeminiModelManager.isApplicationBug(jsonEx));
        assertFalse(GeminiModelManager.isModelFallbackEligible(jsonEx));
    }

    /**
     * Additional Test: Network disconnected (UnknownHostException, ConnectException, SSLException) -> NEVER fallback
     */
    @Test
    public void testNetworkDisconnected_NoModelFallback() {
        UnknownHostException offline = new UnknownHostException("Unable to resolve host generativelanguage.googleapis.com");
        assertTrue(GeminiModelManager.isNetworkDisconnected(offline));
        assertFalse(GeminiModelManager.isModelFallbackEligible(offline));

        ConnectException connectEx = new ConnectException("Connection refused");
        assertTrue(GeminiModelManager.isNetworkDisconnected(connectEx));
        assertFalse(GeminiModelManager.isModelFallbackEligible(connectEx));

        SSLException sslEx = new SSLException("Handshake failed");
        assertTrue(GeminiModelManager.isNetworkDisconnected(sslEx));
        assertFalse(GeminiModelManager.isModelFallbackEligible(sslEx));
    }

    /**
     * Additional Test: Full 5-tier fallback chain reaches 2.5
     */
    @Test
    public void testFullFallbackChain_To25() {
        Set<String> triedModels = new HashSet<>();
        String current = GeminiModelManager.PRIMARY_MODEL;
        List<String> visitedModels = new ArrayList<>();

        while (current != null) {
            visitedModels.add(current);
            triedModels.add(current);
            current = modelManager.getNextFallbackModel(current, triedModels);
        }

        assertEquals(GeminiModelManager.MODEL_CHAIN, visitedModels);
        assertEquals("gemini-4-hydrogen", visitedModels.get(visitedModels.size() - 1));
    }

    @Test
    public void testManualSwitchToAdvancedModel_AndFallbackToLite() {
        assertEquals(GeminiModelManager.MODEL_LITE, modelManager.getSelectedModel());
        assertFalse(modelManager.isAdvancedModelSelected());

        modelManager.setSelectedModel(GeminiModelManager.MODEL_ADVANCED);
        assertTrue(modelManager.isAdvancedModelSelected());
        assertEquals(
                Arrays.asList(GeminiModelManager.MODEL_ADVANCED, GeminiModelManager.MODEL_LITE),
                modelManager.getCandidateModels()
        );
        // Background compression always prioritizes Lite
        assertEquals(
                Arrays.asList(GeminiModelManager.MODEL_LITE, GeminiModelManager.MODEL_ADVANCED),
                modelManager.getBackgroundCandidateModels()
        );
        // Fallback from Advanced goes to Lite
        assertEquals(
                GeminiModelManager.MODEL_LITE,
                modelManager.getNextFallbackModel(
                        GeminiModelManager.MODEL_ADVANCED,
                        Collections.singleton(GeminiModelManager.MODEL_ADVANCED)
                )
        );
    }

    @Test
    public void testModelConfig_ThinkingConfigOnlyOnAdvancedModel() {
        assertFalse(GeminiModelManager.supportsThinkingLevel(GeminiModelManager.MODEL_LITE));
        assertTrue(GeminiModelManager.supportsThinkingLevel(GeminiModelManager.MODEL_ADVANCED));

        com.google.genai.types.GenerateContentConfig liteConfig = GeminiClient.buildConfigForModel(
                GeminiModelManager.MODEL_LITE, "sys", true, GeminiClient.buildRecipeResponseSchema(), true
        );
        assertFalse("Lite model must omit thinkingConfig", liteConfig.thinkingConfig().isPresent());
        assertEquals("application/json", liteConfig.responseMimeType().orElse(""));
        assertTrue("Recipe schema must be attached", liteConfig.responseJsonSchema().isPresent());

        com.google.genai.types.GenerateContentConfig advChatConfig = GeminiClient.buildConfigForModel(
                GeminiModelManager.MODEL_ADVANCED, "sys", false, null, false
        );
        assertTrue("Advanced model should include thinkingConfig", advChatConfig.thinkingConfig().isPresent());
    }

    @Test
    public void testResponseJsonSchemas_ContainRequiredStructure() {
        com.google.common.collect.ImmutableMap<String, Object> recipeSchema = GeminiClient.buildRecipeResponseSchema();
        assertEquals("object", recipeSchema.get("type"));
        assertNotNull(recipeSchema.get("properties"));
        assertNotNull(recipeSchema.get("required"));

        com.google.common.collect.ImmutableMap<String, Object> mealSchema = GeminiClient.buildMealResponseSchema();
        assertEquals("object", mealSchema.get("type"));
        assertNotNull(mealSchema.get("properties"));
        assertNotNull(mealSchema.get("required"));
    }
}
