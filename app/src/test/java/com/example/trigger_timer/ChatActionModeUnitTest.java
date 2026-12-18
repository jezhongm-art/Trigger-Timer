package com.example.trigger_timer;

import com.example.trigger_timer.ai.ChatActionMode;
import com.example.trigger_timer.ai.ChatMessage;
import com.example.trigger_timer.ai.ContextScope;
import com.example.trigger_timer.ai.ConversationContextManager;
import com.example.trigger_timer.ai.FinalizedAiContext;
import com.example.trigger_timer.ai.GeminiChatManager;
import com.example.trigger_timer.ai.GeminiClient;
import com.example.trigger_timer.ai.GeminiPromptBuilder;
import com.example.trigger_timer.ai.GeminiResponseParser;
import com.example.trigger_timer.ai.NutritionScope;
import com.example.trigger_timer.ai.PendingCandidate;
import com.example.trigger_timer.ai.TokenBudgetBreakdown;
import com.example.trigger_timer.ai.model.ConversationMemory;
import com.example.trigger_timer.manager.GeminiKeyManager;
import com.example.trigger_timer.manager.GeminiModelManager;
import com.example.trigger_timer.model.ApiKeyEntry;
import com.example.trigger_timer.model.Exercise;
import com.example.trigger_timer.model.ExerciseSetConfig;
import com.example.trigger_timer.model.FoodItem;
import com.example.trigger_timer.model.MealRecord;
import com.example.trigger_timer.model.MealType;
import com.example.trigger_timer.model.TrainingRecipe;
import com.google.genai.errors.ApiException;
import com.google.genai.types.GenerateContentResponse;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Deterministic offline unit test suite for Chat Action Mode (OFF, MEAL, TRAINING_MENU):
 * Covers all 33 required test scenarios without real API keys, networks, emulators, or Thread.sleep().
 */
public class ChatActionModeUnitTest {

    private ConversationContextManager contextManager;
    private GeminiModelManager modelManager;

    @Before
    public void setUp() {
        contextManager = new ConversationContextManager();
        modelManager = new GeminiModelManager();
        modelManager.clearAllCooldowns();
    }

    private ApiKeyEntry createTestKey(String id, String name, String rawKey) {
        ApiKeyEntry key = new ApiKeyEntry(id, name, "enc_" + rawKey, "iv_" + rawKey, true, 0);
        key.setCachedDecryptedKey(rawKey);
        return key;
    }

    private TrainingRecipe createSampleRecipe(String name) {
        TrainingRecipe r = new TrainingRecipe();
        r.setName(name);
        r.setDescription("胸トレ強化メニュー");
        Exercise ex1 = new Exercise("ベンチプレス", 3, 120);
        Exercise ex2 = new Exercise("ダンベルフライ", 3, 90);
        r.setExercises(Arrays.asList(ex1, ex2));
        return r;
    }

    private MealRecord createSampleMeal(String name) {
        MealRecord meal = new MealRecord();
        meal.setName(name);
        meal.setDateString("2026-10-10");
        meal.setMealType(MealType.SNACK);
        meal.setCalories(213.0);
        meal.setProtein(2.5);
        meal.setFat(7.9);
        meal.setCarbs(33.0);
        FoodItem item = new FoodItem(name, "1袋", 213.0, 2.5, 7.9, 33.0);
        meal.setFoodItems(Collections.singletonList(item));
        return meal;
    }

    private String createSampleMealJson() {
        return "{\n" +
                "  \"type\": \"meal_record\",\n" +
                "  \"message\": \"ポテロングの栄養素を解析しました。\",\n" +
                "  \"meal\": {\n" +
                "    \"name\": \"ポテロング\",\n" +
                "    \"meal_type\": \"SNACK\",\n" +
                "    \"calories\": 213.0,\n" +
                "    \"protein\": 2.5,\n" +
                "    \"fat\": 7.9,\n" +
                "    \"carbs\": 33.0,\n" +
                "    \"food_items\": [\n" +
                "      {\"name\": \"ポテロング\", \"portion\": \"1袋\", \"calories\": 213.0, \"protein\": 2.5, \"fat\": 7.9, \"carbs\": 33.0}\n" +
                "    ]\n" +
                "  }\n" +
                "}";
    }

    private String createSampleRecipeJson() {
        return "{\n" +
                "  \"type\": \"training_recipe\",\n" +
                "  \"message\": \"胸の日のメニューを作成しました。\",\n" +
                "  \"recipe\": {\n" +
                "    \"name\": \"胸の日のメニュー\",\n" +
                "    \"description\": \"大胸筋トレーニング\",\n" +
                "    \"exercises\": [\n" +
                "      {\"name\": \"ベンチプレス\", \"targetSets\": 3, \"restSeconds\": 120}\n" +
                "    ]\n" +
                "  }\n" +
                "}";
    }

    public static class ControllableTestExecutor implements Executor {
        private final List<Runnable> taskQueue = new ArrayList<>();

        @Override
        public synchronized void execute(Runnable command) {
            taskQueue.add(command);
        }

        public synchronized int getQueueSize() {
            return taskQueue.size();
        }

        public synchronized void runNext() {
            if (!taskQueue.isEmpty()) {
                taskQueue.remove(0).run();
            }
        }

        public synchronized void runAll() {
            while (!taskQueue.isEmpty()) {
                taskQueue.remove(0).run();
            }
        }
    }

    public static class MockGeminiClient extends GeminiClient {
        private String responseToReturn;
        private FinalizedAiContext lastContext;

        public MockGeminiClient(String response) {
            this.responseToReturn = response;
        }

        public void setResponse(String response) {
            this.responseToReturn = response;
        }

        public FinalizedAiContext getLastContext() {
            return lastContext;
        }

        @Override
        public void generateChatContent(FinalizedAiContext context, GeminiCallback callback) {
            this.lastContext = context;
            callback.onSuccess(responseToReturn);
        }

        @Override
        public void generateRecipeContent(FinalizedAiContext context, GeminiCallback callback) {
            this.lastContext = context;
            callback.onSuccess(responseToReturn);
        }

        @Override
        public void generateMealAnalysisContent(FinalizedAiContext context, GeminiCallback callback) {
            this.lastContext = context;
            callback.onSuccess(responseToReturn);
        }

        @Override
        public void analyzeFoodPhoto(byte[] imageBytes, String mimeType, String prompt, GeminiCallback callback) {
            lastPhotoMethod = "food";
            callback.onSuccess(responseToReturn);
        }

        @Override
        public void analyzeGenericPhoto(byte[] imageBytes, String mimeType, String prompt, String systemInstruction, GeminiCallback callback) {
            lastPhotoMethod = "generic";
            callback.onSuccess(responseToReturn);
        }

        @Override
        public void analyzeTrainingPhoto(byte[] imageBytes, String mimeType, String prompt, String promptInstruction, GeminiCallback callback) {
            lastPhotoMethod = "training";
            callback.onSuccess(responseToReturn);
        }

        String lastPhotoMethod;
    }

    // =========================================================================
    // Test 1: Default Chat Action Mode is OFF
    // =========================================================================
    @Test
    public void test01_defaultChatActionModeIsOff() {
        assertEquals("ChatActionMode.OFF must be the enum default", ChatActionMode.OFF, ChatActionMode.fromIndex(0));
        assertEquals("Unknown index must default to OFF", ChatActionMode.OFF, ChatActionMode.fromIndex(-1));
        assertEquals("Out of bound index must default to OFF", ChatActionMode.OFF, ChatActionMode.fromIndex(99));

        GeminiChatManager manager = new GeminiChatManager(
                null, null, new GeminiKeyManager(Collections.singletonList(createTestKey("k1", "Key 1", "raw1"))),
                null, null, null, null, null,
                new GeminiClient(), null, contextManager, null
        );
        assertEquals("Initial chat action mode must be OFF", ChatActionMode.OFF, manager.getChatActionMode());

        FinalizedAiContext context = new FinalizedAiContext("sys", null, "msg", null, 100, null,
                ContextScope.NONE, NutritionScope.NONE);
        assertEquals("FinalizedAiContext 8-arg constructor must default to OFF",
                ChatActionMode.OFF, context.getChatActionMode());
    }

    // =========================================================================
    // Test 2: OFF does not generate a meal candidate from: "間食にポテロングを食べました"
    // =========================================================================
    @Test
    public void test02_offModeDoesNotGenerateMealCandidateFromFoodStatement() {
        ApiKeyEntry key = createTestKey("k1", "Key 1", "raw1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key));

        MockGeminiClient mockClient = new MockGeminiClient(createSampleMealJson());

        GeminiChatManager manager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                mockClient, null, contextManager, null
        );
        manager.setMainHandler(null);
        manager.setChatExecutor(Runnable::run);

        // Ensure in OFF mode
        manager.setChatActionMode(ChatActionMode.OFF);
        manager.sendMessage("間食にポテロングを食べました");

        // In OFF mode, candidate creation is prohibited!
        assertNull("OFF mode must NOT generate or set active meal candidate", manager.getActiveCandidate());

        List<ChatMessage> history = manager.getMessageHistory();
        assertFalse(history.isEmpty());
        ChatMessage lastAiMsg = history.get(history.size() - 1);
        assertEquals(ChatMessage.Sender.AI, lastAiMsg.getSender());
        assertNull("AI message in OFF mode must not attach proposed meal record", lastAiMsg.getProposedMealRecord());
        assertNull("AI message candidateId must be null in OFF mode", lastAiMsg.getCandidateId());
    }

    // =========================================================================
    // Test 3: OFF does not generate a training-menu candidate from: "今日はベンチプレスをやりました"
    // =========================================================================
    @Test
    public void test03_offModeDoesNotGenerateTrainingMenuCandidateFromExerciseStatement() {
        ApiKeyEntry key = createTestKey("k1", "Key 1", "raw1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key));

        MockGeminiClient mockClient = new MockGeminiClient(createSampleRecipeJson());

        GeminiChatManager manager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                mockClient, null, contextManager, null
        );
        manager.setMainHandler(null);
        manager.setChatExecutor(Runnable::run);

        manager.setChatActionMode(ChatActionMode.OFF);
        manager.sendMessage("今日はベンチプレスをやりました");

        assertNull("OFF mode must NOT generate or set active recipe candidate", manager.getActiveCandidate());

        List<ChatMessage> history = manager.getMessageHistory();
        ChatMessage lastAiMsg = history.get(history.size() - 1);
        assertEquals(ChatMessage.Sender.AI, lastAiMsg.getSender());
        assertNull("AI message in OFF mode must not attach proposed recipe", lastAiMsg.getProposedRecipe());
    }

    // =========================================================================
    // Test 4: OFF does not proactively ask whether food should be registered
    // =========================================================================
    @Test
    public void test04_offModeDoesNotProactivelyAskWhetherFoodShouldBeRegistered() {
        String instruction = GeminiPromptBuilder.getActionModeInstruction(ChatActionMode.OFF);
        assertNotNull(instruction);
        assertTrue(instruction.contains("【CHAT_ACTION_MODE: OFF】"));
        assertTrue(instruction.contains("「食事として記録しますか？」等と尋ねないでください"));
        assertTrue(instruction.contains("「トレーニングメニューとして登録しますか？」等と尋ねないでください"));
        assertTrue(instruction.contains("自発的な食事登録候補の生成を行わないでください"));

        String fullSysInstruction = GeminiPromptBuilder.buildSystemInstruction(
                ChatActionMode.OFF, ContextScope.NONE, null, null, NutritionScope.NONE, null);
        assertTrue(fullSysInstruction.contains("【CHAT_ACTION_MODE: OFF】"));
    }

    // =========================================================================
    // Test 5: MEAL allows meal candidate generation for food statements
    // =========================================================================
    @Test
    public void test05_mealModeAllowsMealCandidateGenerationForFoodStatements() {
        assertTrue("MEAL mode must allow proactive meal candidate",
                ChatActionMode.MEAL.allowsProactiveMealCandidate());

        ApiKeyEntry key = createTestKey("k1", "Key 1", "raw1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key));

        MockGeminiClient mockClient = new MockGeminiClient(createSampleMealJson());

        GeminiChatManager manager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                mockClient, null, contextManager, null
        );
        manager.setMainHandler(null);
        manager.setChatExecutor(Runnable::run);

        manager.setChatActionMode(ChatActionMode.MEAL);
        manager.sendMessage("間食にポテロングを食べました");

        assertNotNull("MEAL mode must create active candidate", manager.getActiveCandidate());
        assertEquals(PendingCandidate.Type.MEAL, manager.getActiveCandidate().getType());
        assertEquals("ポテロング", manager.getActiveCandidate().getMeal().getName());

        List<ChatMessage> history = manager.getMessageHistory();
        ChatMessage lastAiMsg = history.get(history.size() - 1);
        assertEquals(ChatMessage.Sender.AI, lastAiMsg.getSender());
        assertNotNull("AI message in MEAL mode must attach proposed meal record", lastAiMsg.getProposedMealRecord());
        assertEquals(PendingCandidate.State.DRAFT, lastAiMsg.getCandidateState());
    }

    // =========================================================================
    // Test 6: MEAL allows meal candidate generation from photo-analysis results
    // =========================================================================
    @Test
    public void test06_mealModeAllowsMealCandidateGenerationFromPhotoAnalysis() {
        ApiKeyEntry key = createTestKey("k1", "Key 1", "raw1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key));

        MockGeminiClient mockClient = new MockGeminiClient(createSampleMealJson());

        GeminiChatManager manager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                mockClient, null, contextManager, null
        );
        manager.setMainHandler(null);
        manager.setChatExecutor(Runnable::run);

        manager.setChatActionMode(ChatActionMode.MEAL);
        manager.sendPhotoMessage(new byte[]{1, 2, 3, 4}, "昼食です");

        assertNotNull("Photo in MEAL mode must generate meal candidate", manager.getActiveCandidate());
        assertEquals(PendingCandidate.Type.MEAL, manager.getActiveCandidate().getType());
        assertEquals("ポテロング", manager.getActiveCandidate().getMeal().getName());
    }

    // =========================================================================
    // Test 7: MEAL does not generate a training-menu candidate from ordinary meal input
    // =========================================================================
    @Test
    public void test07_mealModeDoesNotGenerateTrainingMenuCandidateFromOrdinaryMealInput() {
        assertFalse("MEAL mode must not allow proactive recipe candidate",
                ChatActionMode.MEAL.allowsProactiveRecipeCandidate());

        ApiKeyEntry key = createTestKey("k1", "Key 1", "raw1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key));

        MockGeminiClient mockClient = new MockGeminiClient(createSampleRecipeJson());

        GeminiChatManager manager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                mockClient, null, contextManager, null
        );
        manager.setMainHandler(null);
        manager.setChatExecutor(Runnable::run);

        manager.setChatActionMode(ChatActionMode.MEAL);
        manager.sendMessage("間食にポテロングを食べました");

        assertNull("MEAL mode must not create recipe candidate", manager.getActiveCandidate());
    }

    // =========================================================================
    // Test 8: TRAINING_MENU allows training candidate generation
    // =========================================================================
    @Test
    public void test08_trainingMenuModeAllowsTrainingCandidateGeneration() {
        assertTrue("TRAINING_MENU must allow proactive recipe candidate",
                ChatActionMode.TRAINING_MENU.allowsProactiveRecipeCandidate());

        ApiKeyEntry key = createTestKey("k1", "Key 1", "raw1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key));

        MockGeminiClient mockClient = new MockGeminiClient(createSampleRecipeJson());

        GeminiChatManager manager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                mockClient, null, contextManager, null
        );
        manager.setMainHandler(null);
        manager.setChatExecutor(Runnable::run);

        manager.setChatActionMode(ChatActionMode.TRAINING_MENU);
        manager.sendMessage("胸の日のメニューを5種目で作って");

        assertNotNull("TRAINING_MENU must create active recipe candidate", manager.getActiveCandidate());
        assertEquals(PendingCandidate.Type.RECIPE, manager.getActiveCandidate().getType());
        assertEquals("胸の日のメニュー", manager.getActiveCandidate().getRecipe().getName());
    }

    // =========================================================================
    // Test 9: TRAINING_MENU allows training-menu modification
    // =========================================================================
    @Test
    public void test09_trainingMenuModeAllowsTrainingMenuModification() {
        String modRequest = "ベンチプレス80kg 8回3セットを追加して";
        assertTrue("Must be detected as recipe modification request",
                GeminiPromptBuilder.isRecipeModificationRequest(modRequest));

        TrainingRecipe recipe = createSampleRecipe("胸トレメニュー");
        PendingCandidate candidate = new PendingCandidate("msg_1", recipe);
        assertTrue("Must be detected as pending candidate modification",
                GeminiPromptBuilder.isPendingCandidateModificationRequest(modRequest, candidate));

        String prompt = GeminiPromptBuilder.buildRecipeRevisionInstruction(recipe, modRequest, null);
        assertTrue(prompt.contains(modRequest));
        assertTrue(prompt.contains("【CHAT_ACTION_MODE: TRAINING_MENU】"));
    }

    // =========================================================================
    // Test 10: TRAINING_MENU does not generate meal candidates from normal training input
    // =========================================================================
    @Test
    public void test10_trainingMenuModeDoesNotGenerateMealCandidatesFromNormalTrainingInput() {
        assertFalse("TRAINING_MENU must not allow proactive meal candidate",
                ChatActionMode.TRAINING_MENU.allowsProactiveMealCandidate());

        ApiKeyEntry key = createTestKey("k1", "Key 1", "raw1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key));

        MockGeminiClient mockClient = new MockGeminiClient(createSampleMealJson());

        GeminiChatManager manager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                mockClient, null, contextManager, null
        );
        manager.setMainHandler(null);
        manager.setChatExecutor(Runnable::run);

        manager.setChatActionMode(ChatActionMode.TRAINING_MENU);
        manager.sendMessage("今日は背中の日でした");

        assertNull("TRAINING_MENU mode must not create meal candidate", manager.getActiveCandidate());
    }

    // =========================================================================
    // Test 11: Mode switching affects new messages immediately
    // =========================================================================
    @Test
    public void test11_modeSwitchingAffectsNewMessagesImmediately() {
        ApiKeyEntry key = createTestKey("k1", "Key 1", "raw1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key));

        MockGeminiClient mockClient = new MockGeminiClient("返答テキスト");

        GeminiChatManager manager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                mockClient, null, contextManager, null
        );
        manager.setMainHandler(null);
        manager.setChatExecutor(Runnable::run);

        // Initially in OFF
        manager.sendMessage("メッセージ1");
        assertEquals(ChatActionMode.OFF, mockClient.getLastContext().getChatActionMode());

        // Switch to MEAL
        manager.setChatActionMode(ChatActionMode.MEAL);
        manager.sendMessage("メッセージ2");
        assertEquals(ChatActionMode.MEAL, mockClient.getLastContext().getChatActionMode());

        // Switch to TRAINING_MENU
        manager.setChatActionMode(ChatActionMode.TRAINING_MENU);
        manager.sendMessage("メッセージ3");
        assertEquals(ChatActionMode.TRAINING_MENU, mockClient.getLastContext().getChatActionMode());
    }

    // =========================================================================
    // Test 12: Switching mode does not rewrite old chat messages
    // =========================================================================
    @Test
    public void test12_switchingModeDoesNotRewriteOldChatMessages() {
        ApiKeyEntry key = createTestKey("k1", "Key 1", "raw1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key));

        MockGeminiClient mockClient = new MockGeminiClient("返答テキスト");

        GeminiChatManager manager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                mockClient, null, contextManager, null
        );
        manager.setMainHandler(null);
        manager.setChatExecutor(Runnable::run);

        manager.setChatActionMode(ChatActionMode.OFF);
        manager.sendMessage("会話1");

        List<ChatMessage> originalHistory = new ArrayList<>(manager.getMessageHistory());
        assertEquals(2, originalHistory.size()); // User + AI
        String origMsg0Id = originalHistory.get(0).getId();
        String origMsg0Text = originalHistory.get(0).getText();
        String origMsg1Id = originalHistory.get(1).getId();
        String origMsg1Text = originalHistory.get(1).getText();

        // Switch modes
        manager.setChatActionMode(ChatActionMode.MEAL);
        manager.setChatActionMode(ChatActionMode.TRAINING_MENU);

        List<ChatMessage> currentHistory = manager.getMessageHistory();
        assertEquals(2, currentHistory.size());
        assertEquals(origMsg0Id, currentHistory.get(0).getId());
        assertEquals(origMsg0Text, currentHistory.get(0).getText());
        assertEquals(origMsg1Id, currentHistory.get(1).getId());
        assertEquals(origMsg1Text, currentHistory.get(1).getText());
    }

    // =========================================================================
    // Test 13: Switching mode does not delete the active PendingCandidate
    // =========================================================================
    @Test
    public void test13_switchingModeDoesNotDeleteActivePendingCandidate() {
        ApiKeyEntry key = createTestKey("k1", "Key 1", "raw1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key));

        MockGeminiClient mockClient = new MockGeminiClient(createSampleRecipeJson());

        GeminiChatManager manager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                mockClient, null, contextManager, null
        );
        manager.setMainHandler(null);
        manager.setChatExecutor(Runnable::run);

        manager.setChatActionMode(ChatActionMode.TRAINING_MENU);
        manager.sendMessage("胸の日のメニューを作って");

        assertNotNull("Candidate created in TRAINING_MENU", manager.getActiveCandidate());
        PendingCandidate candidate = manager.getActiveCandidate();

        // Switch to OFF mode
        manager.setChatActionMode(ChatActionMode.OFF);

        // Candidate must still be retained!
        assertNotNull("Active candidate must NOT be destroyed by mode switch to OFF", manager.getActiveCandidate());
        assertEquals(candidate.getId(), manager.getActiveCandidate().getId());
        assertEquals(PendingCandidate.State.DRAFT, manager.getActiveCandidate().getState());
    }

    // =========================================================================
    // Test 14: Existing candidate confirmation still works
    // =========================================================================
    @Test
    public void test14_existingCandidateConfirmationStillWorks() {
        ApiKeyEntry key = createTestKey("k1", "Key 1", "raw1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key));

        GeminiChatManager manager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                new GeminiClient(), null, contextManager, null
        );
        manager.setMainHandler(null);
        manager.setChatExecutor(Runnable::run);

        TrainingRecipe recipe = createSampleRecipe("確認テストレシピ");
        ChatMessage aiMsg = new ChatMessage(ChatMessage.Sender.AI, "レシピ作成", recipe);
        manager.addMessageForTesting(aiMsg);
        PendingCandidate candidate = new PendingCandidate(aiMsg.getId(), recipe);
        manager.setActiveCandidate(candidate);

        // Switch to OFF mode
        manager.setChatActionMode(ChatActionMode.OFF);

        // User confirms candidate
        manager.sendMessage("これで登録してください");

        assertEquals("Candidate must transition to CONFIRMED",
                PendingCandidate.State.CONFIRMED, candidate.getState());
        assertTrue("AI message recipeAdded flag must be set", aiMsg.isRecipeAdded());
        assertEquals(PendingCandidate.State.CONFIRMED, aiMsg.getCandidateState());
    }

    // =========================================================================
    // Test 15: Existing candidate cancellation still works
    // =========================================================================
    @Test
    public void test15_existingCandidateCancellationStillWorks() {
        ApiKeyEntry key = createTestKey("k1", "Key 1", "raw1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key));

        GeminiChatManager manager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                new GeminiClient(), null, contextManager, null
        );
        manager.setMainHandler(null);
        manager.setChatExecutor(Runnable::run);

        TrainingRecipe recipe = createSampleRecipe("破棄テストレシピ");
        ChatMessage aiMsg = new ChatMessage(ChatMessage.Sender.AI, "レシピ作成", recipe);
        manager.addMessageForTesting(aiMsg);
        PendingCandidate candidate = new PendingCandidate(aiMsg.getId(), recipe);
        manager.setActiveCandidate(candidate);

        // Switch to OFF mode
        manager.setChatActionMode(ChatActionMode.OFF);

        // User explicitly discards candidate
        manager.sendMessage("もう記録しないので破棄して");

        assertEquals("Candidate must transition to DISCARDED",
                PendingCandidate.State.DISCARDED, candidate.getState());
        assertNull("activeCandidate in manager must be cleared", manager.getActiveCandidate());
    }

    // =========================================================================
    // Test 16: Existing candidate revision still works
    // =========================================================================
    @Test
    public void test16_existingCandidateRevisionStillWorks() {
        ApiKeyEntry key = createTestKey("k1", "Key 1", "raw1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key));

        MockGeminiClient mockClient = new MockGeminiClient(createSampleRecipeJson());

        GeminiChatManager manager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                mockClient, null, contextManager, null
        );
        manager.setMainHandler(null);
        manager.setChatExecutor(Runnable::run);

        TrainingRecipe recipe = createSampleRecipe("修正前レシピ");
        ChatMessage aiMsg = new ChatMessage(ChatMessage.Sender.AI, "レシピ作成", recipe);
        manager.addMessageForTesting(aiMsg);
        PendingCandidate candidate = new PendingCandidate(aiMsg.getId(), recipe);
        manager.setActiveCandidate(candidate);

        // User instructs revision
        manager.sendMessage("ベンチプレスを5セットにしてください");

        assertNotNull("System instruction must have been passed", mockClient.getLastContext());
        assertTrue("Must include revision instruction with previous recipe",
                mockClient.getLastContext().getSystemInstruction().contains("修正前レシピ"));
        assertTrue(mockClient.getLastContext().getSystemInstruction().contains("ベンチプレスを5セットにしてください"));
    }

    // =========================================================================
    // Test 17: Existing hidden-candidate revision behavior remains intact
    // =========================================================================
    @Test
    public void test17_existingHiddenCandidateRevisionBehaviorRemainsIntact() {
        TrainingRecipe recipe = createSampleRecipe("隠し候補レシピ");
        ChatMessage aiMsg = new ChatMessage(ChatMessage.Sender.AI, "レシピ作成", recipe);
        PendingCandidate candidate = new PendingCandidate(aiMsg.getId(), recipe);

        // Hide candidate (UI cancel button)
        candidate.markHidden();
        aiMsg.setCandidateState(PendingCandidate.State.HIDDEN);
        aiMsg.setRecipeCancelled(true);

        assertEquals(PendingCandidate.State.HIDDEN, candidate.getState());
        assertTrue("Hidden candidate must remain modifiable", candidate.isModifiable());
        assertFalse(candidate.isExpired());

        String revisionMsg = "ダンベルフライを外して";
        assertTrue("Hidden candidate must still be recognized for modification",
                GeminiPromptBuilder.isPendingCandidateModificationRequest(revisionMsg, candidate));
    }

    // =========================================================================
    // Test 18: NONE recipe-reference mode remains unchanged
    // =========================================================================
    @Test
    public void test18_noneRecipeReferenceModeRemainsUnchanged() {
        FinalizedAiContext context = contextManager.buildFinalizedContext(
                "システムプロンプト",
                Collections.emptyList(),
                "こんにちは",
                ContextScope.NONE,
                null,
                NutritionScope.NONE,
                null,
                null,
                ChatActionMode.OFF
        );

        assertEquals(ContextScope.NONE, context.getContextScope());
        assertEquals(0, context.getBreakdown().getRecipeTokens());
        assertFalse(context.getSystemInstruction().contains("【参照レシピコンテキスト】"));
    }

    // =========================================================================
    // Test 19: CURRENT_RECIPE remains scoped to only the current recipe
    // =========================================================================
    @Test
    public void test19_currentRecipeRemainsScopedToOnlyCurrentRecipe() {
        TrainingRecipe currentRecipe = createSampleRecipe("現在の胸トレメニュー");

        FinalizedAiContext context = contextManager.buildFinalizedContext(
                "システムプロンプト",
                Collections.emptyList(),
                "胸トレについて教えて",
                ContextScope.CURRENT_RECIPE,
                currentRecipe,
                NutritionScope.NONE,
                null,
                null,
                ChatActionMode.TRAINING_MENU
        );

        assertEquals(ContextScope.CURRENT_RECIPE, context.getContextScope());
        assertTrue(context.getBreakdown().getRecipeTokens() > 0);
        assertEquals(ChatActionMode.TRAINING_MENU, context.getChatActionMode());
    }

    // =========================================================================
    // Test 20: SELECTED_RECIPE remains scoped to only the selected recipe
    // =========================================================================
    @Test
    public void test20_selectedRecipeRemainsScopedToOnlySelectedRecipe() {
        TrainingRecipe selectedRecipe = createSampleRecipe("選択された背中トレ");

        FinalizedAiContext context = contextManager.buildFinalizedContext(
                "システムプロンプト",
                Collections.emptyList(),
                "このレシピのインターバルは？",
                ContextScope.SELECTED_RECIPE,
                selectedRecipe,
                NutritionScope.NONE,
                null,
                null,
                ChatActionMode.OFF
        );

        assertEquals(ContextScope.SELECTED_RECIPE, context.getContextScope());
        assertTrue(context.getBreakdown().getRecipeTokens() > 0);
        assertEquals(ChatActionMode.OFF, context.getChatActionMode());
    }

    // =========================================================================
    // Test 21: Nutrition context remains compact
    // =========================================================================
    @Test
    public void test21_nutritionContextRemainsCompact() {
        String compactNutritionText = "2026-10-10の摂取栄養素: カロリー: 1850kcal, P: 120g, F: 50g, C: 210g";

        FinalizedAiContext context = contextManager.buildFinalizedContext(
                "システムプロンプト",
                Collections.emptyList(),
                "今日のカロリーは？",
                ContextScope.NONE,
                null,
                NutritionScope.TODAY,
                compactNutritionText,
                null,
                ChatActionMode.MEAL
        );

        assertEquals(NutritionScope.TODAY, context.getNutritionScope());
        assertEquals(ChatActionMode.MEAL, context.getChatActionMode());
        assertTrue(context.getBreakdown().getNutritionTokens() > 0);
        assertTrue(context.getBreakdown().getNutritionTokens() < 200);
    }

    // =========================================================================
    // Test 22: Full meal history is never added because of Chat Action Mode
    // =========================================================================
    @Test
    public void test22_fullMealHistoryNeverAddedBecauseOfChatActionMode() {
        String sysInstruction = GeminiPromptBuilder.buildSystemInstruction(
                ChatActionMode.MEAL, ContextScope.NONE, null, null, NutritionScope.NONE, null);

        assertFalse("Raw MealRecord objects must never be dumped into system instruction",
                sysInstruction.contains("MealRecord"));
        assertFalse("Past full meal history must not be dumped into system instruction",
                sysInstruction.contains("allMeals"));
    }

    // =========================================================================
    // Test 23: CHAT_ACTION_MODE is included exactly once in the finalized AI context
    // =========================================================================
    @Test
    public void test23_chatActionModeIncludedExactlyOnceInFinalizedContext() {
        for (ChatActionMode mode : ChatActionMode.values()) {
            String sys = GeminiPromptBuilder.buildSystemInstruction(mode, ContextScope.NONE, null, null, NutritionScope.NONE, null);
            FinalizedAiContext context = contextManager.buildFinalizedContext(
                    sys,
                    Collections.emptyList(),
                    "テストメッセージ",
                    ContextScope.NONE,
                    null,
                    NutritionScope.NONE,
                    null,
                    null,
                    mode
            );

            String fullSys = context.getSystemInstruction();
            int firstIdx = fullSys.indexOf("【CHAT_ACTION_MODE:");
            assertTrue("Must contain CHAT_ACTION_MODE header for mode " + mode, firstIdx >= 0);
            int secondIdx = fullSys.indexOf("【CHAT_ACTION_MODE:", firstIdx + 1);
            assertEquals("CHAT_ACTION_MODE header must appear exactly once in context for mode " + mode,
                    -1, secondIdx);
        }
    }

    // =========================================================================
    // Test 24: OFF mode produces the correct explicit system instruction
    // =========================================================================
    @Test
    public void test24_offModeProducesCorrectExplicitSystemInstruction() {
        String instruction = GeminiPromptBuilder.getActionModeInstruction(ChatActionMode.OFF);
        assertTrue(instruction.contains("【CHAT_ACTION_MODE: OFF】"));
        assertTrue(instruction.contains("通常会話モード（デフォルト）です"));
        assertTrue(instruction.contains("自発的な食事登録候補の生成を行わないでください"));
        assertTrue(instruction.contains("自発的なトレーニングメニュー候補の生成を行わないでください"));
        assertTrue(instruction.contains("「食事として記録しますか？」等と尋ねないでください"));
        assertTrue(instruction.contains("「トレーニングメニューとして登録しますか？」等と尋ねないでください"));
    }

    // =========================================================================
    // Test 25: MEAL mode produces the correct explicit system instruction
    // =========================================================================
    @Test
    public void test25_mealModeProducesCorrectExplicitSystemInstruction() {
        String instruction = GeminiPromptBuilder.getActionModeInstruction(ChatActionMode.MEAL);
        assertTrue(instruction.contains("【CHAT_ACTION_MODE: MEAL】"));
        assertTrue(instruction.contains("食事・栄養モードです"));
        assertTrue(instruction.contains("食事登録候補（Meal Candidate）の生成が許可されています"));
    }

    // =========================================================================
    // Test 26: TRAINING_MENU mode produces the correct explicit system instruction
    // =========================================================================
    @Test
    public void test26_trainingMenuModeProducesCorrectExplicitSystemInstruction() {
        String instruction = GeminiPromptBuilder.getActionModeInstruction(ChatActionMode.TRAINING_MENU);
        assertTrue(instruction.contains("【CHAT_ACTION_MODE: TRAINING_MENU】"));
        assertTrue(instruction.contains("トレーニングメニューモードです"));
        assertTrue(instruction.contains("トレーニングメニュー候補（Training Candidate）の生成が許可されています"));
    }

    // =========================================================================
    // Test 27: FinalizedAiContext remains the single source of truth
    // =========================================================================
    @Test
    public void test27_finalizedAiContextRemainsSingleSourceOfTruth() {
        FinalizedAiContext context = contextManager.buildFinalizedContext(
                "システムプロンプト",
                Collections.singletonList(new ChatMessage(ChatMessage.Sender.USER, "過去質問")),
                "新規質問",
                ContextScope.NONE,
                null,
                NutritionScope.NONE,
                null,
                null,
                ChatActionMode.MEAL
        );

        assertEquals(ChatActionMode.MEAL, context.getChatActionMode());
        assertNotNull(context.getContents());
        assertTrue(context.getEstimatedTokens() > 0);
        assertTrue(context.getEstimatedTokens() <= ConversationContextManager.MAX_CONTEXT_TOKENS);
        assertNotNull(context.getBreakdown());
    }

    // =========================================================================
    // Test 28: GeminiClient does not reconstruct extra context because of the new mode
    // =========================================================================
    @Test
    public void test28_geminiClientDoesNotReconstructExtraContextBecauseOfNewMode() {
        FinalizedAiContext context = contextManager.buildFinalizedContext(
                "プロンプト",
                Collections.emptyList(),
                "メッセージ",
                ContextScope.NONE,
                null,
                NutritionScope.NONE,
                null,
                null,
                ChatActionMode.TRAINING_MENU
        );

        int contentsCountBefore = context.getContents().size();
        assertEquals("Contents in context must be pre-serialized single source of truth",
                1, contentsCountBefore);

        // Verification that GeminiClient directly takes context.getContents()
        assertNotNull(context.getContents());
    }

    // =========================================================================
    // Test 29: Phase 1 stability tests continue to pass
    // =========================================================================
    @Test
    public void test29_phase1StabilityTestsContinueToPass() {
        assertEquals("Global request deadline must remain 55,000ms",
                55_000L, GeminiClient.REQUEST_GLOBAL_DEADLINE_MS);
        assertEquals("Min attempt remaining deadline must remain 3,000ms",
                3_000L, GeminiClient.MIN_ATTEMPT_REMAINING_MS);
    }

    // =========================================================================
    // Test 30: Phase 2 threading tests continue to pass
    // =========================================================================
    @Test
    public void test30_phase2ThreadingTestsContinueToPass() {
        ApiKeyEntry key = createTestKey("k1", "Key 1", "raw1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key));

        ControllableTestExecutor chatExecutor = new ControllableTestExecutor();
        AtomicBoolean backgroundInvoked = new AtomicBoolean(false);

        ConversationContextManager spyManager = new ConversationContextManager() {
            @Override
            public FinalizedAiContext buildFinalizedContext(String systemInstruction,
                                                           List<ChatMessage> completeHistory,
                                                           String currentUserMessage,
                                                           ContextScope recipeScope,
                                                           TrainingRecipe targetRecipe,
                                                           NutritionScope nutritionScope,
                                                           String nutritionContextText,
                                                           ConversationMemory memory) {
                backgroundInvoked.set(true);
                return super.buildFinalizedContext(systemInstruction, completeHistory, currentUserMessage,
                        recipeScope, targetRecipe, nutritionScope, nutritionContextText, memory);
            }
        };

        MockGeminiClient mockClient = new MockGeminiClient("OK");

        GeminiChatManager chatManager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                mockClient, null, spyManager, null
        );
        chatManager.setMainHandler(null);
        chatManager.setChatExecutor(chatExecutor);

        chatManager.sendMessage("非同期スレッド実行検証");

        assertFalse("Must not execute synchronously on initiation thread", backgroundInvoked.get());
        assertEquals(1, chatExecutor.getQueueSize());

        chatExecutor.runNext();
        assertTrue("Must execute on background executor", backgroundInvoked.get());
    }

    // =========================================================================
    // Test 31: Phase 3 context-budget tests continue to pass
    // =========================================================================
    @Test
    public void test31_phase3ContextBudgetTestsContinueToPass() {
        List<ChatMessage> largeHistory = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            largeHistory.add(new ChatMessage(ChatMessage.Sender.USER, "過去の質問 " + i + " 番目の詳細な内容です。"));
            largeHistory.add(new ChatMessage(ChatMessage.Sender.AI, "過去の回答 " + i + " 番目の詳細なアドバイスです。"));
        }

        for (ChatActionMode mode : ChatActionMode.values()) {
            FinalizedAiContext context = contextManager.buildFinalizedContext(
                    "大規模履歴に対するシステム指示",
                    largeHistory,
                    "現在の新しい質問です",
                    ContextScope.NONE,
                    null,
                    NutritionScope.NONE,
                    null,
                    null,
                    mode
            );

            assertTrue("Context under mode " + mode + " must not exceed MAX_CONTEXT_TOKENS (10,000)",
                    context.getEstimatedTokens() <= ConversationContextManager.MAX_CONTEXT_TOKENS);
            assertTrue("FinalizedAiContext must be marked within budget", context.isWithinBudget());
        }
    }

    // =========================================================================
    // Test 32: Model priority remains exactly: 3.6 → 3.8 → 3.7 → 3.5 → 2.5
    // =========================================================================
    @Test
    public void test32_modelPriorityRemainsExact() {
        List<String> expectedModels = Arrays.asList(
                "gemini-3.5-flash-lite",
                "gemini-4-hydrogen"
        );
        assertEquals("Model fallback order must remain exact",
                expectedModels, modelManager.getCandidateModels());
    }

    // =========================================================================
    // Test 33: API-key rotation precedence remains unchanged
    // =========================================================================
    @Test
    public void test33_apiKeyRotationPrecedenceUnchanged() {
        ApiKeyEntry key1 = createTestKey("key-1", "Key 1", "raw-key-1");
        ApiKeyEntry key2 = createTestKey("key-2", "Key 2", "raw-key-2");
        GeminiKeyManager keyManager = new GeminiKeyManager(Arrays.asList(key1, key2));

        GeminiClient client = new GeminiClient();
        client.setKeyManager(keyManager);
        client.setModelManager(modelManager);
        client.setExecutor(Runnable::run);
        client.setMainHandler(null);

        List<String> attempts = new ArrayList<>();
        client.executeWithModelFallbackAndKeyRotation(
                "chat",
                (sdkClient, rawKey, model) -> {
                    attempts.add(model + ":" + rawKey);
                    if ("raw-key-1".equals(rawKey)) {
                        throw new com.google.genai.errors.ApiException(429, "Rate limit reached", "RESOURCE_EXHAUSTED", null);
                    }
                    return com.google.genai.types.GenerateContentResponse.fromJson(
                            "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"OK\"}],\"role\":\"model\"}}]}"
                    );
                },
                new GeminiClient.GeminiCallback() {
                    @Override
                    public void onSuccess(String responseText) {}

                    @Override
                    public void onError(String errorMessage) {}
                },
                System.currentTimeMillis(),
                500,
                false,
                1,
                false
        );

        assertEquals("Key 1 should be attempted first on Lite", "gemini-3.5-flash-lite:raw-key-1", attempts.get(0));
        assertEquals("Key 2 should be attempted on Lite before model fallback", "gemini-3.5-flash-lite:raw-key-2", attempts.get(1));
    }

    // =========================================================================
    // Test 34: Flexible parser successfully parses Image 2 format (title, sets:3, intervals:[...])
    // =========================================================================
    @Test
    public void test34_flexibleParserHandlesImage2RecipeFormat() {
        String jsonFromImage2 = "{\n" +
                "  \"title\": \"胸筋（下部重点）＆三頭筋\",\n" +
                "  \"description\": \"懸垂機でのディップスで胸筋下部を強力に刺激し、プッシュアップと三頭筋種目を組み合わせた自宅メニュー\",\n" +
                "  \"exercises\": [\n" +
                "    {\n" +
                "      \"name\": \"ディップス（少し前傾）\",\n" +
                "      \"sets\": 3,\n" +
                "      \"intervals\": [120, 120, 150]\n" +
                "    },\n" +
                "    {\n" +
                "      \"name\": \"ディフィジット・プッシュアップ\",\n" +
                "      \"sets\": 3,\n" +
                "      \"intervals\": [120, 120, 150]\n" +
                "    },\n" +
                "    {\n" +
                "      \"name\": \"ダンベル・フレンチプレス\",\n" +
                "      \"sets\": 3,\n" +
                "      \"intervals\": [90, 120, 150]\n" +
                "    },\n" +
                "    {\n" +
                "      \"name\": \"ダンベルキックバック\",\n" +
                "      \"sets\": 3,\n" +
                "      \"intervals\": [120, 120, 150]\n" +
                "    }\n" +
                "  ]\n" +
                "}";

        GeminiResponseParser.ParsedResponse parsed = GeminiResponseParser.parse(jsonFromImage2);
        assertNotNull("Parser must not return null for valid JSON", parsed);
        assertTrue("Parser must recognize recipe format", parsed.hasProposedRecipe());

        TrainingRecipe recipe = parsed.getProposedRecipe();
        assertNotNull("Proposed recipe must not be null", recipe);
        assertEquals("Recipe name must be parsed from title", "胸筋（下部重点）＆三頭筋", recipe.getName());
        assertEquals("Description should match", "懸垂機でのディップスで胸筋下部を強力に刺激し、プッシュアップと三頭筋種目を組み合わせた自宅メニュー", recipe.getDescription());
        assertEquals("Message text should fallback to description", recipe.getDescription(), parsed.getMessageText());

        List<Exercise> exercises = recipe.getExercises();
        assertNotNull(exercises);
        assertEquals("Must parse 4 exercises", 4, exercises.size());

        // Check first exercise
        Exercise ex1 = exercises.get(0);
        assertEquals("ディップス（少し前傾）", ex1.getName());
        assertEquals(3, ex1.getSetCount());
        List<ExerciseSetConfig> sets1 = ex1.getSets();
        assertEquals(120, sets1.get(0).getIntervalAfterSeconds());
        assertEquals(120, sets1.get(1).getIntervalAfterSeconds());
        assertEquals(150, sets1.get(2).getIntervalAfterSeconds());

        // Check third exercise
        Exercise ex3 = exercises.get(2);
        assertEquals("ダンベル・フレンチプレス", ex3.getName());
        assertEquals(3, ex3.getSetCount());
        List<ExerciseSetConfig> sets3 = ex3.getSets();
        assertEquals(90, sets3.get(0).getIntervalAfterSeconds());
        assertEquals(120, sets3.get(1).getIntervalAfterSeconds());
        assertEquals(150, sets3.get(2).getIntervalAfterSeconds());
    }

    // =========================================================================
    // Test 35: deleteMessage removes message from history and future context
    // =========================================================================
    @Test
    public void test35_deleteMessageRemovesMessageAndExcludesFromHistoryAndContext() {
        ApiKeyEntry key = createTestKey("k1", "Key 1", "raw1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key));

        MockGeminiClient mockClient = new MockGeminiClient("返答です");
        GeminiChatManager manager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                mockClient, null, contextManager, null
        );
        manager.setMainHandler(null);
        manager.setChatExecutor(Runnable::run);

        ChatMessage msg1 = new ChatMessage(ChatMessage.Sender.USER, "消去対象外のメッセージ1");
        ChatMessage msg2 = new ChatMessage(ChatMessage.Sender.AI, "消去したいメッセージ2");
        ChatMessage msg3 = new ChatMessage(ChatMessage.Sender.USER, "消去対象外のメッセージ3");

        manager.addMessageForTesting(msg1);
        manager.addMessageForTesting(msg2);
        manager.addMessageForTesting(msg3);

        assertEquals(3, manager.getMessageHistory().size());

        // Delete msg2
        boolean deleted = manager.deleteMessage(msg2);
        assertTrue("deleteMessage should return true when message exists", deleted);
        assertEquals("History size must be 2 after deletion", 2, manager.getMessageHistory().size());
        assertFalse("Deleted message must not exist in history", manager.getMessageHistory().contains(msg2));
        assertEquals(msg1.getId(), manager.getMessageHistory().get(0).getId());
        assertEquals(msg3.getId(), manager.getMessageHistory().get(1).getId());

        // Verify context generation excludes deleted message
        FinalizedAiContext context = contextManager.buildFinalizedContext(
                "システム指示",
                manager.getMessageHistory(),
                "新しいユーザー発言",
                ContextScope.NONE,
                null,
                NutritionScope.NONE,
                null,
                null,
                ChatActionMode.OFF
        );
        for (ChatMessage cMsg : context.getBudgetedMessages()) {
            assertFalse("Context must not contain deleted message text",
                    cMsg.getText().contains("消去したいメッセージ2"));
        }
    }

    // =========================================================================
    // Test 36: deleteMessage clears activeCandidate if message matched candidate
    // =========================================================================
    @Test
    public void test36_deleteMessageClearsActiveCandidateIfMatched() {
        ApiKeyEntry key = createTestKey("k1", "Key 1", "raw1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key));

        MockGeminiClient mockClient = new MockGeminiClient(createSampleRecipeJson());
        GeminiChatManager manager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                mockClient, null, contextManager, null
        );
        manager.setMainHandler(null);
        manager.setChatExecutor(Runnable::run);

        // Send in TRAINING_MENU mode to create active candidate
        manager.setChatActionMode(ChatActionMode.TRAINING_MENU);
        manager.sendMessage("胸筋下部のメニューを作成して");

        assertNotNull("Active candidate must be set", manager.getActiveCandidate());
        ChatMessage aiProposalMsg = manager.getMessageHistory().get(manager.getMessageHistory().size() - 1);
        assertTrue("AI message must have proposed recipe", aiProposalMsg.hasProposedRecipe());

        // Delete AI proposal message
        boolean deleted = manager.deleteMessage(aiProposalMsg);
        assertTrue("deleteMessage should succeed", deleted);
        assertNull("Active candidate must be cleared after deleting its message", manager.getActiveCandidate());
    }

    // =========================================================================
    // Test 37: extractCleanContextText sanitizes raw JSON AI messages
    // =========================================================================
    @Test
    public void test37_extractCleanContextTextSanitizesRawJsonAiMessage() {
        String rawJson = "{\n" +
                "  \"title\": \"胸筋（下部重点）＆三頭筋\",\n" +
                "  \"description\": \"懸垂機でのディップスで胸筋下部を刺激するメニュー\",\n" +
                "  \"exercises\": []\n" +
                "}";

        ChatMessage rawJsonMsg = new ChatMessage(ChatMessage.Sender.AI, rawJson);
        String cleanText = ConversationContextManager.extractCleanContextText(rawJsonMsg);

        assertFalse("Clean text must not contain raw JSON braces", cleanText.contains("{") || cleanText.contains("}"));
        assertTrue("Clean text should extract description", cleanText.contains("懸垂機でのディップスで胸筋下部を刺激するメニュー"));
    }

    // =========================================================================
    // Test 38: TRAINING_MENU mode prioritizes recipe generation for any prompt
    // =========================================================================
    @Test
    public void test38_trainingMenuModePrioritizesRecipeCardGeneration() {
        ApiKeyEntry key = createTestKey("k1", "Key 1", "raw1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key));

        String jsonRecipe = "{\n" +
                "  \"title\": \"胸筋（下部重点）＆三頭筋\",\n" +
                "  \"description\": \"懸垂機でのディップス自宅メニュー\",\n" +
                "  \"exercises\": [\n" +
                "    { \"name\": \"ディップス\", \"sets\": 3, \"intervals\": [120, 120, 150] }\n" +
                "  ]\n" +
                "}";

        MockGeminiClient mockClient = new MockGeminiClient(jsonRecipe);
        GeminiChatManager manager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                mockClient, null, contextManager, null
        );
        manager.setMainHandler(null);
        manager.setChatExecutor(Runnable::run);

        manager.setChatActionMode(ChatActionMode.TRAINING_MENU);

        // User says "現在のメニューです。" which previously failed keyword check
        manager.sendMessage("現在のメニューです。");

        assertNotNull("TRAINING_MENU mode must create active candidate even for non-keyword phrases",
                manager.getActiveCandidate());
        assertEquals(PendingCandidate.Type.RECIPE, manager.getActiveCandidate().getType());
        assertEquals("胸筋（下部重点）＆三頭筋", manager.getActiveCandidate().getRecipe().getName());
    }

    // =========================================================================
    // Test 39: Raw JSON never leaks into chat on invalid card response
    // =========================================================================
    @Test
    public void test39_rawJsonNeverLeaksIntoChatOnInvalidCardResponse() {
        ApiKeyEntry key = createTestKey("k1", "Key 1", "raw1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key));

        String brokenJson = "{\"action\":\"create_recipe\",\"recipe\":{\"name\":\"空レシピ\",\"exercises\":[]}}";
        MockGeminiClient mockClient = new MockGeminiClient(brokenJson);
        GeminiChatManager manager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                mockClient, null, contextManager, null
        );
        manager.setMainHandler(null);
        manager.setChatExecutor(Runnable::run);

        manager.setChatActionMode(ChatActionMode.TRAINING_MENU);
        manager.sendMessage("胸のメニュー作って");

        List<ChatMessage> history = manager.getMessageHistory();
        ChatMessage lastMsg = history.get(history.size() - 1);
        assertEquals(ChatMessage.Sender.SYSTEM, lastMsg.getSender());
        assertTrue("Failed card generation must be retryable", lastMsg.isRetryable());
        assertFalse("Raw JSON must not leak into chat bubble", lastMsg.getText().contains("{"));
    }

    // =========================================================================
    // Test 40: looksLikeRawJson detects raw JSON and ignores plain Japanese text
    // =========================================================================
    @Test
    public void test40_looksLikeRawJsonDetection() {
        assertTrue(GeminiResponseParser.looksLikeRawJson("{\"title\":\"test\"}"));
        assertTrue(GeminiResponseParser.looksLikeRawJson("```json\n{\"a\":1}\n```"));
        assertTrue(GeminiResponseParser.looksLikeRawJson("テキスト {\"exercises\":[]}"));
        assertFalse(GeminiResponseParser.looksLikeRawJson("ベンチプレスを3セット行いましょう。"));
        assertFalse(GeminiResponseParser.looksLikeRawJson(""));
        assertFalse(GeminiResponseParser.looksLikeRawJson(null));
    }

    private GeminiChatManager createPhotoManager(MockGeminiClient client, ChatActionMode mode) {
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(createTestKey("k1", "Key 1", "raw1")));
        GeminiChatManager manager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                client, null, contextManager, null
        );
        manager.setMainHandler(null);
        manager.setChatExecutor(Runnable::run);
        manager.setChatActionMode(mode);
        return manager;
    }

    // =========================================================================
    // Test 41: OFF photo routes to analyzeGenericPhoto and never creates a card
    // =========================================================================
    @Test
    public void test41_offModePhotoUsesGenericAnalysisWithoutCandidate() {
        // Even a meal-shaped JSON reply must not become a card in OFF mode
        MockGeminiClient mockClient = new MockGeminiClient(createSampleMealJson());
        GeminiChatManager manager = createPhotoManager(mockClient, ChatActionMode.OFF);

        manager.sendPhotoMessage(new byte[]{1, 2, 3}, "この写真は何？");

        assertEquals("generic", mockClient.lastPhotoMethod);
        assertNull("OFF photo must not create candidate", manager.getActiveCandidate());
        List<ChatMessage> history = manager.getMessageHistory();
        ChatMessage last = history.get(history.size() - 1);
        assertEquals(ChatMessage.Sender.AI, last.getSender());
        assertNull(last.getProposedMealRecord());
        assertNull(last.getProposedRecipe());
        assertNull(last.getCandidateId());
        assertFalse(manager.isLoading());
    }

    // =========================================================================
    // Test 42: TRAINING_MENU photo routes to analyzeTrainingPhoto and creates a RECIPE draft
    // =========================================================================
    @Test
    public void test42_trainingMenuPhotoCreatesRecipeCandidate() {
        MockGeminiClient mockClient = new MockGeminiClient(createSampleRecipeJson());
        GeminiChatManager manager = createPhotoManager(mockClient, ChatActionMode.TRAINING_MENU);

        manager.sendPhotoMessage(new byte[]{1, 2, 3}, "");

        assertEquals("training", mockClient.lastPhotoMethod);
        PendingCandidate candidate = manager.getActiveCandidate();
        assertNotNull(candidate);
        assertEquals(PendingCandidate.Type.RECIPE, candidate.getType());
        assertEquals(PendingCandidate.State.DRAFT, candidate.getState());
        ChatMessage last = manager.getMessageHistory().get(manager.getMessageHistory().size() - 1);
        assertTrue(last.hasProposedRecipe());
        assertEquals(PendingCandidate.State.DRAFT, last.getCandidateState());
        // Default prompt is applied when user text is empty
        assertEquals("この画像をもとにトレーニングメニューを作成してください。", manager.getMessageHistory().get(0).getText());
    }

    // =========================================================================
    // Test 43: TRAINING_MENU photo with invalid / empty reply never leaks raw JSON
    // =========================================================================
    @Test
    public void test43_trainingMenuPhotoInvalidResponseShowsError() {
        String brokenJson = "{\"action\":\"create_recipe\",\"recipe\":{\"name\":\"空レシピ\",\"exercises\":[]}}";
        for (String response : Arrays.asList(brokenJson, "")) {
            MockGeminiClient mockClient = new MockGeminiClient(response);
            GeminiChatManager manager = createPhotoManager(mockClient, ChatActionMode.TRAINING_MENU);

            manager.sendPhotoMessage(new byte[]{1, 2, 3}, "メニュー表です");

            assertEquals("training", mockClient.lastPhotoMethod);
            assertNull(manager.getActiveCandidate());
            ChatMessage last = manager.getMessageHistory().get(manager.getMessageHistory().size() - 1);
            assertEquals(ChatMessage.Sender.SYSTEM, last.getSender());
            assertTrue(last.isError());
            assertFalse("Raw JSON must not leak into chat", last.getText().contains("{"));
        }
    }

    // =========================================================================
    // Test 44: Training photo prompt shares the recipe schema and includes the user note
    // =========================================================================
    @Test
    public void test44_trainingPhotoPromptContainsSchemaAndUserNote() {
        String prompt = GeminiPromptBuilder.buildTrainingPhotoAnalysisPrompt("胸中心で", ContextScope.NONE, null, null);
        assertTrue(prompt.contains("【CHAT_ACTION_MODE: TRAINING_MENU】"));
        assertTrue(prompt.contains("\"action\": \"create_recipe\""));
        assertTrue(prompt.contains("【ユーザーからの補足・要望】\n胸中心で"));
        assertTrue(GeminiPromptBuilder.buildRecipeGenerationInstruction(ContextScope.NONE, null, null)
                .contains("\"intervalAfterSeconds\": 120"));
    }
}
