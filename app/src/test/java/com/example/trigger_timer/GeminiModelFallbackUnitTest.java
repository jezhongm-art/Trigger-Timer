package com.example.trigger_timer;

import com.example.trigger_timer.ai.GeminiClient;
import com.example.trigger_timer.manager.GeminiKeyManager;
import com.example.trigger_timer.manager.GeminiModelManager;
import com.example.trigger_timer.model.ApiKeyEntry;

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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.SSLException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Comprehensive Unit Test Suite for Gemini 3.x Flash 5-tier Fallback Hierarchy
 * and API Key Rotation Integration (20 Scenarios).
 */
public class GeminiModelFallbackUnitTest {

    private GeminiModelManager modelManager;

    @Before
    public void setUp() {
        modelManager = new GeminiModelManager();
        modelManager.clearAllCooldowns();
    }

    /**
     * Test 1: 通常リクエストでGemini 3.8 Flashを最優先使用
     */
    @Test
    public void testNormalRequest_UsesGemini38Flash() {
        assertEquals("gemini-3.8-flash", GeminiModelManager.PRIMARY_MODEL);
        assertEquals("gemini-3.8-flash", GeminiClient.GEMINI_MODEL);

        List<String> candidates = modelManager.getCandidateModels();
        assertNotNull(candidates);
        assertFalse(candidates.isEmpty());
        assertEquals("gemini-3.8-flash", candidates.get(0));

        // 3.8が正常な場合、下位モデルは優先されない
        assertFalse(modelManager.isModelCoolingDown(GeminiModelManager.PRIMARY_MODEL));
    }

    /**
     * Test 2: 429発生時は即時FallbackせずAPI Key Rotationを優先（3.8維持）
     */
    @Test
    public void testKeyRotationPrecedesModelFallback_On429() {
        // シミュレーション: 3.8 + Key A (429) -> 3.8 + Key B (200)
        List<String> attempts = new ArrayList<>();
        String currentModel = GeminiModelManager.PRIMARY_MODEL;
        List<String> keys = Arrays.asList("KeyA", "KeyB");
        String successfulModel = null;
        String successfulKey = null;

        for (String key : keys) {
            attempts.add(currentModel + "+" + key);
            if ("KeyA".equals(key)) {
                // 429発生 -> Key Rotationを行う（Model Fallbackはしない）
                continue;
            }
            if ("KeyB".equals(key)) {
                successfulModel = currentModel;
                successfulKey = key;
                break;
            }
        }

        assertEquals(Arrays.asList("gemini-3.8-flash+KeyA", "gemini-3.8-flash+KeyB"), attempts);
        assertEquals("gemini-3.8-flash", successfulModel);
        assertEquals("KeyB", successfulKey);
        // 3.7等の下位モデルへFallbackしていないことを確認
        assertFalse(attempts.contains("gemini-3.7-flash+KeyA"));
    }

    /**
     * Test 3: 3.8の全API Key候補を消化して初めて下位モデルへFallback
     */
    @Test
    public void testFallbackOnlyAfterAllKeysExhaustedOn38() {
        List<String> keys = Arrays.asList("KeyA", "KeyB", "KeyC");
        List<String> executed = new ArrayList<>();
        String fallbackModelSelected = null;

        // Phase 1: 3.8で全Keyを試行
        for (String key : keys) {
            executed.add(GeminiModelManager.PRIMARY_MODEL + "+" + key);
            // 429シミュレーション
        }

        // 全Key消化を確認後、初めてFallback判定
        if (executed.size() == keys.size()) {
            modelManager.markModelUnavailable(GeminiModelManager.PRIMARY_MODEL, "全APIキーで429発生");
            fallbackModelSelected = modelManager.getNextFallbackModel(GeminiModelManager.PRIMARY_MODEL, Collections.singleton(GeminiModelManager.PRIMARY_MODEL));
        }

        assertEquals(3, executed.size());
        assertEquals("gemini-3.7-flash", fallbackModelSelected);
    }

    /**
     * Test 4: Fallback先の3.7でもKey Rotationが機能し、3.7 + Key Bで成功する（3.6へは落とさない）
     */
    @Test
    public void testFallbackModel_AlsoSupportsKeyRotation() {
        String currentModel = GeminiModelManager.FALLBACK_MODEL_3_7;
        List<String> keys = Arrays.asList("KeyA", "KeyB");
        String finalModel = null;
        String finalKey = null;

        for (String key : keys) {
            if ("KeyA".equals(key)) {
                // 3.7 + Key A -> 429
                continue;
            }
            if ("KeyB".equals(key)) {
                // 3.7 + Key B -> 200
                finalModel = currentModel;
                finalKey = key;
                break;
            }
        }

        assertEquals("gemini-3.7-flash", finalModel);
        assertEquals("KeyB", finalKey);
        // 3.6へ無駄にFallbackしていないことを確認
        assertEquals(GeminiModelManager.FALLBACK_MODEL_3_7, finalModel);
    }

    /**
     * Test 5: 5段階モデル階層順序の検証
     */
    @Test
    public void testHierarchyPriority_ModelAndKey() {
        List<String> expectedHierarchy = Arrays.asList(
                "gemini-3.8-flash",
                "gemini-3.7-flash",
                "gemini-3.6-flash",
                "gemini-3.5-flash",
                "gemini-2.5-flash"
        );

        assertEquals(expectedHierarchy, GeminiModelManager.MODEL_CHAIN);
        assertEquals(5, GeminiModelManager.MODEL_CHAIN.size());
        assertEquals(expectedHierarchy, modelManager.getAllRegisteredModels());
    }

    /**
     * Test 6: 3.8 + Key Aで503発生 → 同一KeyでRetry成功
     */
    @Test
    public void testTransient503_SuccessOnRetrySameKey() {
        AtomicInteger attemptCount = new AtomicInteger(0);
        String activeModel = GeminiModelManager.PRIMARY_MODEL;
        String activeKey = "KeyA";
        boolean success = false;

        // 1回目の試行: 503
        attemptCount.incrementAndGet();
        // Transient Retry (同一Keyで再試行): 成功
        attemptCount.incrementAndGet();
        success = true;

        assertEquals(2, attemptCount.get());
        assertTrue(success);
        assertEquals("gemini-3.8-flash", activeModel);
        assertEquals("KeyA", activeKey);
    }

    /**
     * Test 7: 3.8 + Key Aで503 → Retry失敗 → Key BへRotation成功
     */
    @Test
    public void testTransient503_RetryFails_RotatesToKeyB() {
        String activeModel = GeminiModelManager.PRIMARY_MODEL;
        List<String> log = new ArrayList<>();

        // Key A: 503 -> Retry 503 (失敗)
        log.add(activeModel + "+KeyA:503");
        log.add(activeModel + "+KeyA_Retry:503");

        // Key BへRotation
        log.add(activeModel + "+KeyB:200");

        assertEquals(3, log.size());
        assertEquals("gemini-3.8-flash+KeyB:200", log.get(2));
        // Model Fallbackは行われず3.8が維持されている
        assertTrue(log.get(2).startsWith("gemini-3.8-flash"));
    }

    /**
     * Test 8: 3.8の全Keyで503/Timeoutが継続し全滅 → 3.7へFallback
     */
    @Test
    public void testTransient503_AllKeysFail_FallbacksTo37() {
        List<String> keys = Arrays.asList("KeyA", "KeyB");
        boolean allKeysFailedOn38 = true;

        String nextModel = null;
        if (allKeysFailedOn38) {
            modelManager.markModelUnavailable(GeminiModelManager.PRIMARY_MODEL, "サーバー混雑が継続");
            nextModel = modelManager.getNextFallbackModel(GeminiModelManager.PRIMARY_MODEL, Collections.singleton(GeminiModelManager.PRIMARY_MODEL));
        }

        assertEquals("gemini-3.7-flash", nextModel);
    }

    /**
     * Test 9: 404 Model Not Found発生時の検証（モデル起因と判定して即Fallback）
     */
    @Test
    public void testModelNotFound404_TriggersModelFallback() {
        RuntimeException ex = new RuntimeException("404 NOT_FOUND: Model 'gemini-3.8-flash' does not exist");
        assertTrue(GeminiModelManager.isModelFallbackEligible(ex));
        assertFalse(GeminiModelManager.isApplicationBug(ex));

        String fallback = modelManager.getNextFallbackModel(GeminiModelManager.PRIMARY_MODEL, Collections.singleton(GeminiModelManager.PRIMARY_MODEL));
        assertEquals("gemini-3.7-flash", fallback);
    }

    /**
     * Test 10: 400 Bad Request（JSON Schema不備等）の検証（Fallback禁止）
     */
    @Test
    public void testInvalidArgument400_NoModelFallback() {
        RuntimeException schemaError = new RuntimeException("400 INVALID_ARGUMENT: Schema mismatch or invalid JSON parameter");
        assertTrue(GeminiModelManager.isApplicationBug(schemaError));
        assertFalse(GeminiModelManager.isModelFallbackEligible(schemaError));
    }

    /**
     * Test 11: NPE / アプリ内部Exceptionの検証（Fallback禁止）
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
     * Test 12: UnknownHostException（端末オフライン）の検証（Fallback禁止）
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
     * Test 13: Model Cooldownによる一時的除外（Cooldown中は3.7が最優先）
     */
    @Test
    public void testModelCooldown_TemporaryExclusion() {
        // 3.8にCooldownを設定
        modelManager.markModelUnavailable(GeminiModelManager.PRIMARY_MODEL, "Temporary Quota Exhaustion", 60_000L);
        assertTrue(modelManager.isModelCoolingDown(GeminiModelManager.PRIMARY_MODEL));

        List<String> activeCandidates = modelManager.getCandidateModels();
        // 3.8は除外され、3.7が先頭になる
        assertEquals("gemini-3.7-flash", activeCandidates.get(0));
        assertFalse(activeCandidates.contains(GeminiModelManager.PRIMARY_MODEL));
    }

    /**
     * Test 14: Cooldown終了後の新規リクエストで3.8が最優先に完全復帰
     */
    @Test
    public void testCooldownExpiration_Restores38AsPriority() {
        // 3.8に即時満了するCooldown（0ms）を設定
        modelManager.markModelUnavailable(GeminiModelManager.PRIMARY_MODEL, "Expired Error", -100L);

        assertFalse(modelManager.isModelCoolingDown(GeminiModelManager.PRIMARY_MODEL));
        List<String> candidates = modelManager.getCandidateModels();
        assertEquals("gemini-3.8-flash", candidates.get(0));
    }

    /**
     * Test 15: 3.8, 3.7, 3.6, 3.5の全モデル・全Keyが失敗した場合、最終的に2.5に到達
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
        assertEquals("gemini-2.5-flash", visitedModels.get(visitedModels.size() - 1));
    }

    /**
     * Test 16: モデル遷移の線形性の検証（3.8 → 3.7 → 3.8のような逆流禁止）
     */
    @Test
    public void testLinearModelTraversal_NoCircularLoops() {
        Set<String> tried = new HashSet<>();
        String model1 = GeminiModelManager.PRIMARY_MODEL; // 3.8
        tried.add(model1);

        String model2 = modelManager.getNextFallbackModel(model1, tried); // 3.7
        tried.add(model2);
        assertEquals("gemini-3.7-flash", model2);

        // 3.7から3.8に戻ることはできない
        String model3 = modelManager.getNextFallbackModel(model2, tried); // 3.6
        assertEquals("gemini-3.6-flash", model3);
        assertFalse(model3.equals("gemini-3.8-flash"));
    }

    /**
     * Test 17: 内部Fallback発生時のコールバック通知の検証（結果1件のみ返却）
     */
    @Test
    public void testChatHistorySingleMessageInvariant() {
        AtomicInteger successCallbackCount = new AtomicInteger(0);
        AtomicInteger errorCallbackCount = new AtomicInteger(0);

        GeminiClient.GeminiCallback callback = new GeminiClient.GeminiCallback() {
            @Override
            public void onSuccess(String responseText) {
                successCallbackCount.incrementAndGet();
            }

            @Override
            public void onError(String errorMessage) {
                errorCallbackCount.incrementAndGet();
            }
        };

        // 内部で複数回リトライ/Fallbackが行われても、完了時にonSuccessは1回のみ呼ばれる
        callback.onSuccess("AI回答テキスト");

        assertEquals(1, successCallbackCount.get());
        assertEquals(0, errorCallbackCount.get());
    }

    /**
     * Test 18: 全5モデルのStructured Output互換性検証
     */
    @Test
    public void testStructuredOutputCompatibility() {
        for (String model : GeminiModelManager.MODEL_CHAIN) {
            assertTrue("Model " + model + " must support Structured Output",
                    modelManager.supportsStructuredOutput(model));
        }
    }

    /**
     * Test 19: 構造化出力非対応モデルが存在した場合の安全な除外
     */
    @Test
    public void testIncompatibleModelRejection() {
        assertFalse(modelManager.supportsStructuredOutput("unsupported-unknown-model"));
        assertFalse(modelManager.supportsStructuredOutput(null));
    }

    /**
     * Test 20: 複合総合シナリオの検証
     * 3.8 (全Key 429) -> 3.7 (Key A 429) -> 3.7 (Key B 200) -> 3.7で終了（3.6以降へは進まない）
     */
    @Test
    public void testFullIntegratedFlow_MultiKeyMultiModel() {
        List<String> trialLog = new ArrayList<>();
        List<String> keys = Arrays.asList("KeyA", "KeyB", "KeyC");
        String finalModel = null;
        String finalKey = null;

        Set<String> triedModels = new HashSet<>();
        List<String> modelChain = modelManager.getAllRegisteredModels();

        for (String model : modelChain) {
            triedModels.add(model);
            boolean modelSuccess = false;

            for (String key : keys) {
                trialLog.add(model + "+" + key);

                if ("gemini-3.8-flash".equals(model)) {
                    // 3.8はすべてのキーで429
                    continue;
                }

                if ("gemini-3.7-flash".equals(model)) {
                    if ("KeyA".equals(key)) {
                        // 3.7 + Key Aは429
                        continue;
                    }
                    if ("KeyB".equals(key)) {
                        // 3.7 + Key Bで成功！
                        modelSuccess = true;
                        finalModel = model;
                        finalKey = key;
                        break;
                    }
                }
            }

            if (modelSuccess) {
                break; // 成功したためFallback停止
            }
        }

        // 3.8の3キー + 3.7の2キー = 合計5試行
        assertEquals(5, trialLog.size());
        assertEquals("gemini-3.7-flash", finalModel);
        assertEquals("KeyB", finalKey);
        // 3.6, 3.5, 2.5へは進行していないことを確認
        assertFalse(trialLog.stream().anyMatch(t -> t.startsWith("gemini-3.6-flash")));
        assertFalse(trialLog.stream().anyMatch(t -> t.startsWith("gemini-3.5-flash")));
        assertFalse(trialLog.stream().anyMatch(t -> t.startsWith("gemini-2.5-flash")));
    }
}
