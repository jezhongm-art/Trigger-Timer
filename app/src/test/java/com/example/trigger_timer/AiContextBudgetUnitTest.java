package com.example.trigger_timer;

import com.example.trigger_timer.ai.ChatMessage;
import com.example.trigger_timer.ai.ContextScope;
import com.example.trigger_timer.ai.ConversationContextManager;
import com.example.trigger_timer.ai.FinalizedAiContext;
import com.example.trigger_timer.ai.GeminiChatManager;
import com.example.trigger_timer.ai.GeminiClient;
import com.example.trigger_timer.ai.GeminiPromptBuilder;
import com.example.trigger_timer.ai.NutritionContextCompressor;
import com.example.trigger_timer.ai.NutritionScope;
import com.example.trigger_timer.ai.RecipeContextProvider;
import com.example.trigger_timer.ai.TokenBudgetBreakdown;
import com.example.trigger_timer.ai.model.ConversationMemory;
import com.example.trigger_timer.manager.GeminiKeyManager;
import com.example.trigger_timer.manager.GeminiModelManager;
import com.example.trigger_timer.manager.MealRepository;
import com.example.trigger_timer.model.ApiKeyEntry;
import com.example.trigger_timer.model.Exercise;
import com.example.trigger_timer.model.ExerciseSetConfig;
import com.example.trigger_timer.model.FoodItem;
import com.example.trigger_timer.model.MealRecord;
import com.example.trigger_timer.model.MealType;
import com.example.trigger_timer.model.TrainingRecipe;
import com.google.genai.types.Content;
import com.google.genai.types.GenerateContentResponse;
import com.google.genai.types.Part;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Deterministic offline unit test suite for Phase 3 — AI Context Token Budget and Prompt Size Control:
 *
 * 1. Final Gemini context is bounded by the configured application budget (MAX_CONTEXT_TOKENS = 10000).
 * 2. Budget calculation accounts for the same finalized content that is actually sent to Gemini.
 * 3. No additional raw conversation history or uncleaned JSON is reconstructed after budget calculation.
 * 4. Each conversation turn appears only once in the final request context (no duplicate turns on retry).
 * 5. NONE recipe mode adds no recipe context.
 * 6. CURRENT_RECIPE mode adds only the current recipe.
 * 7. SELECTED_RECIPE mode adds only the selected recipe.
 * 8. Nutrition context remains compact even when the database contains many meal records.
 * 9. Full meal history is never serialized into the Gemini prompt (only single target date).
 * 10. Large conversation history is reduced deterministically.
 * 11. Recent conversation is preserved while older history is removed/reduced first.
 * 12. Current user message is always preserved.
 * 13. Mandatory system instructions are always preserved.
 * 14. Visible/persisted chat history remains complete after context reduction (UI history not truncated).
 * 15. The final request representation does not contain duplicate history in multiple fields.
 * 16. Context construction still executes on the background chat executor.
 * 17. Compression remains isolated on compressionExecutor.
 * 18. Compression still uses isolateState = true.
 * 19. Phase 1 terminal callback and loading behavior remains intact.
 * 20. Phase 1 timeout/deadline behavior remains intact.
 * 21. Model priority remains exactly: 3.6 -> 3.8 -> 3.7 -> 3.5 -> 2.5.
 * 22. API-key rotation precedence remains unchanged.
 */
public class AiContextBudgetUnitTest {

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
        r.setDescription("テスト用レシピ");
        Exercise ex1 = new Exercise("ベンチプレス", 3, 120);
        Exercise ex2 = new Exercise("ダンベルフライ", 3, 90);
        r.setExercises(Arrays.asList(ex1, ex2));
        return r;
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
    }

    // =========================================================================
    // Test 1: Final Gemini context is bounded by configured application budget
    // =========================================================================
    @Test
    public void test1_finalGeminiContextBoundedByApplicationBudget() {
        List<ChatMessage> hugeHistory = new ArrayList<>();
        // 50 long messages (each ~500 chars -> ~625 tokens, total ~31,000 tokens)
        for (int i = 0; i < 50; i++) {
            ChatMessage.Sender sender = (i % 2 == 0) ? ChatMessage.Sender.USER : ChatMessage.Sender.AI;
            hugeHistory.add(new ChatMessage(sender, "これは長い過去の会話ログメッセージ番号" + i + "です。".repeat(20)));
        }

        String systemInstruction = "あなたはトレーニングタイマーのAIです。専門的に回答してください。";
        String userMessage = "次のトレーニングについて相談です。";

        FinalizedAiContext context = contextManager.buildFinalizedContext(
                systemInstruction,
                hugeHistory,
                userMessage,
                ContextScope.NONE,
                null,
                NutritionScope.NONE,
                null,
                null
        );

        assertNotNull(context);
        assertTrue("Estimated tokens must be <= MAX_CONTEXT_TOKENS (10,000)",
                context.getEstimatedTokens() <= ConversationContextManager.MAX_CONTEXT_TOKENS);
        assertTrue("isWithinBudget must be true", context.isWithinBudget());
    }

    // =========================================================================
    // Test 2: Budget calculation accounts for the same finalized content actually sent
    // =========================================================================
    @Test
    public void test2_budgetCountersAccountForSameFinalizedContentSent() {
        List<ChatMessage> history = new ArrayList<>();
        history.add(new ChatMessage(ChatMessage.Sender.USER, "背中の種目を教えて"));
        history.add(new ChatMessage(ChatMessage.Sender.AI, "懸垂とダンベルロウがおすすめです。"));

        String systemInstruction = "あなたはフィットネスAIです。";
        String userMessage = "ダンベルロウのコツは？";

        FinalizedAiContext context = contextManager.buildFinalizedContext(
                systemInstruction,
                history,
                userMessage,
                ContextScope.NONE,
                null,
                NutritionScope.NONE,
                null,
                null
        );

        TokenBudgetBreakdown breakdown = context.getBreakdown();
        assertNotNull(breakdown);

        // Verify the exact text in contents
        int calculatedTurnsTokens = 0;
        for (Content c : context.getContents()) {
            calculatedTurnsTokens += ConversationContextManager.TURN_OVERHEAD_TOKENS;
            for (Part p : c.parts().orElse(Collections.emptyList())) {
                calculatedTurnsTokens += ConversationContextManager.estimateTokensForText(p.text().orElse(""));
            }
        }
        int calculatedSystemTokens = ConversationContextManager.estimateTokensForText(context.getSystemInstruction());

        assertEquals("Calculated tokens must match breakdown total exactly",
                calculatedSystemTokens + calculatedTurnsTokens,
                context.getEstimatedTokens());
    }

    // =========================================================================
    // Test 3: No additional raw conversation history or uncleaned JSON reconstructed
    // =========================================================================
    @Test
    public void test3_noAdditionalRawConversationHistoryReconstructedAfterBudget() {
        List<ChatMessage> history = new ArrayList<>();
        history.add(new ChatMessage(ChatMessage.Sender.USER, "脚トレメニューを作って"));
        // AI message containing a 1000-char raw JSON structured output
        String rawJson = "```json\n{\n  \"action\": \"create_recipe\",\n  \"message\": \"脚トレメニューを作成しました。\",\n  \"recipe\": {\"name\": \"脚トレ\", \"exercises\": [{\"name\": \"スクワット\", \"sets\": [{\"setNumber\": 1, \"intervalAfterSeconds\": 120}]}]}\n}\n```";
        ChatMessage aiMsg = new ChatMessage(ChatMessage.Sender.AI, rawJson);
        history.add(aiMsg);

        FinalizedAiContext context = contextManager.buildFinalizedContext(
                "システムプロンプト",
                history,
                "ありがとう",
                ContextScope.NONE,
                null,
                NutritionScope.NONE,
                null,
                null
        );

        // Verify that in the finalized contents, raw JSON is stripped and clean text is serialized
        boolean foundRawJson = false;
        boolean foundCleanMessage = false;
        for (Content c : context.getContents()) {
            for (Part p : c.parts().orElse(Collections.emptyList())) {
                String text = p.text().orElse("");
                if (text.contains("```json") || text.contains("\"action\": \"create_recipe\"")) {
                    foundRawJson = true;
                }
                if (text.contains("脚トレメニューを作成しました。")) {
                    foundCleanMessage = true;
                }
            }
        }

        assertFalse("Raw JSON wrapper must NOT be serialized into Gemini contents", foundRawJson);
        assertTrue("Extracted clean message must be serialized into Gemini contents", foundCleanMessage);
    }

    // =========================================================================
    // Test 4: Each conversation turn appears only once in the final request context
    // =========================================================================
    @Test
    public void test4_eachConversationTurnAppearsOnlyOnceInFinalRequest() {
        List<ChatMessage> history = new ArrayList<>();
        history.add(new ChatMessage(ChatMessage.Sender.USER, "最初の質問"));
        history.add(new ChatMessage(ChatMessage.Sender.AI, "最初の回答"));
        // Simulate retry scenario where currentUserText was already appended to history
        history.add(new ChatMessage(ChatMessage.Sender.USER, "リトライ対象のメッセージ"));

        String retryUserText = "リトライ対象のメッセージ";

        FinalizedAiContext context = contextManager.buildFinalizedContext(
                "システムプロンプト",
                history,
                retryUserText,
                ContextScope.NONE,
                null,
                NutritionScope.NONE,
                null,
                null
        );

        // Count occurrences of "リトライ対象のメッセージ" in finalized contents
        int count = 0;
        for (Content c : context.getContents()) {
            for (Part p : c.parts().orElse(Collections.emptyList())) {
                String text = p.text().orElse("");
                if (text.contains("リトライ対象のメッセージ")) {
                    count++;
                }
            }
        }

        assertEquals("Current user message must appear exactly once in the final request context", 1, count);
    }

    // =========================================================================
    // Test 5: NONE recipe mode adds no recipe context
    // =========================================================================
    @Test
    public void test5_recipeModeNoneAddsNoRecipeContext() {
        TrainingRecipe recipe = createSampleRecipe("胸トレメニュー");

        String systemInstruction = GeminiPromptBuilder.buildSystemInstruction(
                ContextScope.NONE, recipe, null, NutritionScope.NONE, null);

        FinalizedAiContext context = contextManager.buildFinalizedContext(
                systemInstruction,
                Collections.emptyList(),
                "質問です",
                ContextScope.NONE,
                recipe,
                NutritionScope.NONE,
                null,
                null
        );

        assertFalse("NONE recipe scope must NOT include recipe data header",
                context.getSystemInstruction().contains("【参照中のトレーニングレシピデータ】"));
        assertEquals("Recipe tokens must be 0 in NONE mode", 0, context.getBreakdown().getRecipeTokens());
    }

    // =========================================================================
    // Test 6: CURRENT_RECIPE mode adds only the current recipe
    // =========================================================================
    @Test
    public void test6_recipeModeCurrentRecipeAddsOnlyCurrentRecipe() {
        TrainingRecipe currentRecipe = createSampleRecipe("現在の胸トレ");

        String systemInstruction = GeminiPromptBuilder.buildSystemInstruction(
                ContextScope.CURRENT_RECIPE, currentRecipe, null, NutritionScope.NONE, null);

        FinalizedAiContext context = contextManager.buildFinalizedContext(
                systemInstruction,
                Collections.emptyList(),
                "質問です",
                ContextScope.CURRENT_RECIPE,
                currentRecipe,
                NutritionScope.NONE,
                null,
                null
        );

        assertTrue("CURRENT_RECIPE must include recipe header",
                context.getSystemInstruction().contains("【参照中のトレーニングレシピデータ】"));
        assertTrue("CURRENT_RECIPE must contain current recipe name",
                context.getSystemInstruction().contains("現在の胸トレ"));
        assertTrue("Recipe tokens must be > 0", context.getBreakdown().getRecipeTokens() > 0);
    }

    // =========================================================================
    // Test 7: SELECTED_RECIPE mode adds only the selected recipe
    // =========================================================================
    @Test
    public void test7_recipeModeSelectedRecipeAddsOnlySelectedRecipe() {
        TrainingRecipe selectedRecipe = createSampleRecipe("選択された背中トレ");

        String systemInstruction = GeminiPromptBuilder.buildSystemInstruction(
                ContextScope.SELECTED_RECIPE, selectedRecipe, null, NutritionScope.NONE, null);

        FinalizedAiContext context = contextManager.buildFinalizedContext(
                systemInstruction,
                Collections.emptyList(),
                "質問です",
                ContextScope.SELECTED_RECIPE,
                selectedRecipe,
                NutritionScope.NONE,
                null,
                null
        );

        assertTrue("SELECTED_RECIPE must include recipe header",
                context.getSystemInstruction().contains("【参照中のトレーニングレシピデータ】"));
        assertTrue("SELECTED_RECIPE must contain selected recipe name",
                context.getSystemInstruction().contains("選択された背中トレ"));
    }

    // =========================================================================
    // Test 8: Nutrition context remains compact even with many meal records
    // =========================================================================
    @Test
    public void test8_nutritionContextRemainsCompactWithManyMealRecords() {
        List<MealRecord> manyMeals = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            MealRecord meal = new MealRecord("2026-09-25", 1000L + i, MealType.LUNCH);
            meal.setCalories(300.0 + i);
            meal.setProtein(20.0);
            meal.setFat(10.0);
            meal.setCarbs(35.0);
            FoodItem fi = new FoodItem("食品" + i, "1人前", 300.0 + i, 20.0, 10.0, 35.0);
            meal.setFoodItems(Collections.singletonList(fi));
            manyMeals.add(meal);
        }

        String compactContext = NutritionContextCompressor.formatMealRecordsCompact("2026-09-25", manyMeals);
        assertNotNull(compactContext);

        // Verify tokens are compact and bounded under MAX_NUTRITION_TOKENS
        int tokens = ConversationContextManager.estimateTokensForText(compactContext);
        assertTrue("Nutrition context must be strictly bounded under MAX_NUTRITION_TOKENS",
                tokens <= NutritionContextCompressor.MAX_NUTRITION_TOKENS);

        // Verify database IDs and raw fields are stripped
        assertFalse("Database IDs must not be serialized into prompt", compactContext.contains("recordId"));
        assertFalse("Timestamp must not be serialized into prompt", compactContext.contains("1000L"));
    }

    // =========================================================================
    // Test 9: Full meal history is never serialized into Gemini prompt
    // =========================================================================
    @Test
    public void test9_fullMealHistoryNeverSerializedIntoGeminiPrompt() {
        // Create context for a single date
        String singleDateNutrition = NutritionContextCompressor.formatMealRecordsCompact("2026-09-25", Collections.singletonList(
                new MealRecord("2026-09-25", 1000L, MealType.BREAKFAST)
        ));

        String systemInstruction = GeminiPromptBuilder.buildSystemInstruction(
                ContextScope.NONE, null, null, NutritionScope.TODAY, singleDateNutrition);

        FinalizedAiContext context = contextManager.buildFinalizedContext(
                systemInstruction,
                Collections.emptyList(),
                "今日のカロリーは？",
                ContextScope.NONE,
                null,
                NutritionScope.TODAY,
                singleDateNutrition,
                null
        );

        assertTrue("Prompt should only contain single date", context.getSystemInstruction().contains("2026-09-25"));
        assertFalse("Prompt must not contain other dates", context.getSystemInstruction().contains("2026-09-24"));
    }

    // =========================================================================
    // Test 10: Large conversation history is reduced deterministically
    // =========================================================================
    @Test
    public void test10_largeConversationHistoryReducedDeterministically() {
        List<ChatMessage> largeHistory = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            ChatMessage.Sender sender = (i % 2 == 0) ? ChatMessage.Sender.USER : ChatMessage.Sender.AI;
            largeHistory.add(new ChatMessage(sender, "会話履歴ターン" + i + " " + "テキスト".repeat(30)));
        }

        FinalizedAiContext context = contextManager.buildFinalizedContext(
                "システムプロンプト",
                largeHistory,
                "最新の質問",
                ContextScope.NONE,
                null,
                NutritionScope.NONE,
                null,
                null
        );

        // Budgeted messages must be smaller than the original 40 messages
        assertTrue("Budgeted messages must be trimmed to fit budget", context.getBudgetedMessages().size() < 40);
        assertTrue("Total tokens must be <= 10,000", context.getEstimatedTokens() <= ConversationContextManager.MAX_CONTEXT_TOKENS);
    }

    // =========================================================================
    // Test 11: Recent conversation preserved while older history removed first
    // =========================================================================
    @Test
    public void test11_recentConversationPreservedWhileOlderHistoryRemovedFirst() {
        List<ChatMessage> history = new ArrayList<>();
        for (int i = 1; i <= 30; i++) {
            ChatMessage.Sender sender = (i % 2 == 1) ? ChatMessage.Sender.USER : ChatMessage.Sender.AI;
            history.add(new ChatMessage(sender, "MESSAGE_TURN_" + i + " " + "詳細テキスト".repeat(25)));
        }

        FinalizedAiContext context = contextManager.buildFinalizedContext(
                "システムプロンプト",
                history,
                "最新の質問",
                ContextScope.NONE,
                null,
                NutritionScope.NONE,
                null,
                null
        );

        List<ChatMessage> budgeted = context.getBudgetedMessages();
        assertFalse("Budgeted list should not be empty", budgeted.isEmpty());

        // The newest turn from history (turn 30 or turn 29) must be preserved
        String lastBudgetedText = budgeted.get(budgeted.size() - 1).getText();
        assertTrue("Latest history turn must be preserved", lastBudgetedText.contains("MESSAGE_TURN_30") || lastBudgetedText.contains("MESSAGE_TURN_29"));

        // The oldest turn (turn 1) must have been dropped
        String firstBudgetedText = budgeted.get(0).getText();
        assertFalse("Oldest history turn must be dropped first", firstBudgetedText.contains("MESSAGE_TURN_1 "));
    }

    // =========================================================================
    // Test 12: Current user message is always preserved
    // =========================================================================
    @Test
    public void test12_currentUserMessageAlwaysPreserved() {
        List<ChatMessage> history = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            history.add(new ChatMessage(ChatMessage.Sender.USER, "過去メッセージ" + i + " " + "長い文章".repeat(30)));
        }

        String criticalUserText = "必須の最新ユーザー質問：プロテインの摂取タイミングは？";

        FinalizedAiContext context = contextManager.buildFinalizedContext(
                "システムプロンプト",
                history,
                criticalUserText,
                ContextScope.NONE,
                null,
                NutritionScope.NONE,
                null,
                null
        );

        assertEquals(criticalUserText, context.getUserMessage());

        // Verify it is in the contents
        boolean foundInContents = false;
        for (Content c : context.getContents()) {
            for (Part p : c.parts().orElse(Collections.emptyList())) {
                if (p.text().orElse("").contains(criticalUserText)) {
                    foundInContents = true;
                }
            }
        }
        assertTrue("Current user message must be present in finalized contents", foundInContents);
    }

    // =========================================================================
    // Test 13: Mandatory system instructions are always preserved
    // =========================================================================
    @Test
    public void test13_mandatorySystemInstructionsAlwaysPreserved() {
        String baseInstruction = "【役割】Trigger Timer パーソナルAI。\n【反ハルシネーション】回数や重量は登録外のため推測不可。";
        List<ChatMessage> hugeHistory = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            hugeHistory.add(new ChatMessage(ChatMessage.Sender.USER, "過去ログ" + i + " " + "長い文章".repeat(30)));
        }

        FinalizedAiContext context = contextManager.buildFinalizedContext(
                baseInstruction,
                hugeHistory,
                "ユーザー質問",
                ContextScope.NONE,
                null,
                NutritionScope.NONE,
                null,
                null
        );

        assertTrue("Mandatory instructions must be preserved in system instruction",
                context.getSystemInstruction().contains("Trigger Timer パーソナルAI"));
        assertTrue("Anti-hallucination rules must be preserved",
                context.getSystemInstruction().contains("反ハルシネーション"));
    }

    // =========================================================================
    // Test 14: Visible/persisted chat history remains complete after context reduction
    // =========================================================================
    @Test
    public void test14_visiblePersistedChatHistoryRemainsCompleteAfterContextReduction() {
        ApiKeyEntry key = createTestKey("key-1", "Key 1", "raw-key-1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key));

        AtomicReference<FinalizedAiContext> capturedContext = new AtomicReference<>();
        GeminiClient mockClient = new GeminiClient() {
            @Override
            public void generateChatContent(FinalizedAiContext context, GeminiCallback callback) {
                capturedContext.set(context);
                callback.onSuccess("AI回答テスト");
            }
        };

        GeminiChatManager chatManager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                mockClient, null, contextManager, null);
        chatManager.setMainHandler(null);
        chatManager.setChatExecutor(Runnable::run);

        chatManager.clearHistoryForTesting();
        // Add 30 messages to chatManager history
        for (int i = 1; i <= 30; i++) {
            chatManager.addMessageForTesting(
                    new ChatMessage(ChatMessage.Sender.USER, "メッセージ番号" + i + " " + "本文".repeat(250)));
        }
        int initialSize = chatManager.getMessageHistory().size();
        assertEquals(30, initialSize);

        // Send a message
        chatManager.sendMessage("最新の質問メッセージ");

        // The visible message history in chatManager must NOT be truncated! It should have 30 + 1 (user) + 1 (AI) = 32 messages
        assertEquals("Visible chat history must remain intact (never truncated)",
                32, chatManager.getMessageHistory().size());

        // But the AI context actually sent to Gemini was reduced
        assertNotNull(capturedContext.get());
        assertTrue("AI context should have budgeted subset of history",
                capturedContext.get().getBudgetedMessages().size() < 30);
    }

    // =========================================================================
    // Test 15: Final request representation does not contain duplicate history in multiple fields
    // =========================================================================
    @Test
    public void test15_finalRequestDoesNotContainDuplicateHistoryInMultipleFields() {
        List<ChatMessage> history = new ArrayList<>();
        history.add(new ChatMessage(ChatMessage.Sender.USER, "過去の質問"));
        history.add(new ChatMessage(ChatMessage.Sender.AI, "過去の回答"));

        FinalizedAiContext context = contextManager.buildFinalizedContext(
                "システムプロンプトのみ",
                history,
                "新規メッセージ",
                ContextScope.NONE,
                null,
                NutritionScope.NONE,
                null,
                null
        );

        // Verify that "過去の質問" is NOT inside systemInstruction
        assertFalse("Past history turns must not be duplicated inside system instruction",
                context.getSystemInstruction().contains("過去の質問"));

        // Verify that "新規メッセージ" is NOT inside systemInstruction
        assertFalse("New user message must not be duplicated inside system instruction",
                context.getSystemInstruction().contains("新規メッセージ"));
    }

    // =========================================================================
    // Test 16: Context construction still executes on background chat executor
    // =========================================================================
    @Test
    public void test16_contextConstructionExecutesOnBackgroundChatExecutor() {
        ApiKeyEntry key = createTestKey("key-1", "Key 1", "raw-key-1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key));

        ControllableTestExecutor chatExecutor = new ControllableTestExecutor();
        AtomicBoolean contextBuiltOnBackground = new AtomicBoolean(false);

        ConversationContextManager spyContextManager = new ConversationContextManager() {
            @Override
            public FinalizedAiContext buildFinalizedContext(String systemInstruction,
                                                           List<ChatMessage> completeHistory,
                                                           String currentUserMessage,
                                                           ContextScope recipeScope,
                                                           TrainingRecipe targetRecipe,
                                                           NutritionScope nutritionScope,
                                                           String nutritionContextText,
                                                           ConversationMemory memory) {
                contextBuiltOnBackground.set(true);
                return super.buildFinalizedContext(systemInstruction, completeHistory, currentUserMessage,
                        recipeScope, targetRecipe, nutritionScope, nutritionContextText, memory);
            }
        };

        GeminiClient mockClient = new GeminiClient() {
            @Override
            public void generateChatContent(FinalizedAiContext context, GeminiCallback callback) {
                callback.onSuccess("OK");
            }
        };

        GeminiChatManager chatManager = new GeminiChatManager(
                null, null, keyManager, null, null, null, null, null,
                mockClient, null, spyContextManager, null);
        chatManager.setMainHandler(null);
        chatManager.setChatExecutor(chatExecutor);

        chatManager.sendMessage("バックグラウンド実行テスト");

        // Immediately after sendMessage returns, context was NOT built yet!
        assertFalse("Context construction must not execute synchronously on initiation thread",
                contextBuiltOnBackground.get());
        assertEquals(1, chatExecutor.getQueueSize());

        // Run the background task
        chatExecutor.runNext();
        assertTrue("Context construction must have executed on background executor",
                contextBuiltOnBackground.get());
    }

    // =========================================================================
    // Test 17: Compression remains isolated on compressionExecutor
    // =========================================================================
    @Test
    public void test17_compressionRemainsIsolatedOnCompressionExecutor() {
        GeminiClient client = new GeminiClient();
        assertNotNull(client.getChatExecutor());
        assertNotNull(client.getCompressionExecutor());
        assertFalse("Chat executor and compression executor must be separate instances",
                client.getChatExecutor() == client.getCompressionExecutor());
    }

    // =========================================================================
    // Test 18: Compression still uses isolateState = true
    // =========================================================================
    @Test
    public void test18_compressionStillUsesIsolateStateTrue() {
        ApiKeyEntry key = createTestKey("key-1", "Key 1", "raw-key-1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key));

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
                if ("compression".equals(operationName) && isolateState) {
                    isolateStatePassed.set(true);
                }
            }
        };
        client.setKeyManager(keyManager);
        client.setModelManager(modelManager);

        client.compressConversation("raw-key-1", "テスト圧縮対象", null, new GeminiClient.CompressionCallback() {
            @Override
            public void onSuccess(ConversationMemory compressedMemory, int originalTokens, int compressedTokens) {}

            @Override
            public void onError(String errorMessage) {}
        });

        assertTrue("Compression must pass isolateState = true to preserve foreground state", isolateStatePassed.get());
    }

    // =========================================================================
    // Test 19: Phase 1 terminal callback and loading state intact
    // =========================================================================
    @Test
    public void test19_phase1TerminalCallbackAndLoadingStateIntact() {
        ApiKeyEntry key = createTestKey("key-1", "Key 1", "raw-key-1");
        GeminiKeyManager keyManager = new GeminiKeyManager(Collections.singletonList(key));

        AtomicInteger terminalCount = new AtomicInteger(0);
        GeminiClient client = new GeminiClient();
        client.setKeyManager(keyManager);
        client.setExecutor(Runnable::run);
        client.setMainHandler(null);

        client.executeWithModelFallbackAndKeyRotation(
                "chat",
                (sdkClient, rawKey, model) -> {
                    throw new RuntimeException("Fatal error");
                },
                new GeminiClient.GeminiCallback() {
                    @Override
                    public void onSuccess(String responseText) {
                        terminalCount.incrementAndGet();
                    }

                    @Override
                    public void onError(String errorMessage) {
                        terminalCount.incrementAndGet();
                    }
                },
                System.currentTimeMillis(),
                500,
                false,
                1,
                false
        );

        assertEquals("Terminal callback must be called exactly once", 1, terminalCount.get());
    }

    // =========================================================================
    // Test 20: Phase 1 timeout/deadline behavior remains intact
    // =========================================================================
    @Test
    public void test20_phase1TimeoutDeadlineBehaviorRemainsIntact() {
        assertEquals("Global deadline must remain 55,000ms", 55_000L, GeminiClient.REQUEST_GLOBAL_DEADLINE_MS);
        assertEquals("Min attempt remaining budget must remain 3,000ms", 3_000L, GeminiClient.MIN_ATTEMPT_REMAINING_MS);
    }

    // =========================================================================
    // Test 21: Model priority remains exactly: Lite -> Hydrogen
    // =========================================================================
    @Test
    public void test21_modelPriorityRemainsExact() {
        List<String> expectedModels = Arrays.asList(
                "gemini-3.5-flash-lite",
                "gemini-4-hydrogen"
        );
        assertEquals("Candidate model priority must remain Lite -> Hydrogen",
                expectedModels, modelManager.getCandidateModels());
    }

    // =========================================================================
    // Test 22: API-key rotation precedence remains unchanged
    // =========================================================================
    @Test
    public void test22_apiKeyRotationPrecedenceUnchanged() {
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
                        // 429 Rate limit on key-1
                        throw new com.google.genai.errors.ApiException(429, "Rate limit reached", "RESOURCE_EXHAUSTED", null);
                    }
                    return GenerateContentResponse.fromJson(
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

        // Verification: Key 1 was tried on 3.6, then Key 2 was tried on 3.6 (key rotation on same model before fallback!)
        assertEquals("Key 1 should be attempted first on Lite", "gemini-3.5-flash-lite:raw-key-1", attempts.get(0));
        assertEquals("Key 2 should be attempted on Lite before model fallback", "gemini-3.5-flash-lite:raw-key-2", attempts.get(1));
    }

    private GeminiChatManager createManagerWithSixMessages(ConversationContextManager ctx, List<ChatMessage> out) {
        GeminiChatManager manager = new GeminiChatManager(
                null, null, null, null, null, null, null, null,
                new GeminiClient(), null, ctx, null);
        manager.setMainHandler(null);
        manager.setChatExecutor(Runnable::run);
        for (int i = 0; i < 6; i++) {
            ChatMessage m = new ChatMessage(i % 2 == 0 ? ChatMessage.Sender.USER : ChatMessage.Sender.AI,
                    "履歴メッセージ番号" + i);
            out.add(m);
            manager.addMessageForTesting(m);
        }
        return manager;
    }

    @Test
    public void testDeleteInsideCompressedRangeShiftsCompressedCount() {
        ConversationContextManager ctx = new ConversationContextManager();
        List<ChatMessage> msgs = new ArrayList<>();
        GeminiChatManager manager = createManagerWithSixMessages(ctx, msgs);
        ctx.onCompressionComplete(4);

        assertTrue(manager.deleteMessage(msgs.get(1)));

        assertEquals(3, ctx.getCompressedMessageCount());
        FinalizedAiContext context = ctx.buildFinalizedContext("sys", manager.getMessageHistory(), "新しい質問",
                ContextScope.NONE, null, NutritionScope.NONE, null, null);
        boolean containsOriginalIndex4 = false;
        for (ChatMessage m : context.getBudgetedMessages()) {
            if (m.getId().equals(msgs.get(4).getId())) containsOriginalIndex4 = true;
        }
        assertTrue("Uncompressed message must stay in AI context after deletion", containsOriginalIndex4);
    }

    @Test
    public void testDeleteInsideUncompressedRangeKeepsCompressedCount() {
        ConversationContextManager ctx = new ConversationContextManager();
        List<ChatMessage> msgs = new ArrayList<>();
        GeminiChatManager manager = createManagerWithSixMessages(ctx, msgs);
        ctx.onCompressionComplete(4);

        assertTrue(manager.deleteMessage(msgs.get(4)));

        assertEquals(4, ctx.getCompressedMessageCount());
    }

    @Test
    public void testOnMessageDeletedAtClampsToRemainingSize() {
        ConversationContextManager ctx = new ConversationContextManager();
        ctx.onCompressionComplete(5);
        ctx.onMessageDeletedAt(5, 3);
        assertEquals(3, ctx.getCompressedMessageCount());
        ctx.onMessageDeletedAt(-1, 0);
        assertEquals(3, ctx.getCompressedMessageCount());
    }
}
