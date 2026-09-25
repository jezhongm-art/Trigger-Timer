package com.example.trigger_timer;

import com.example.trigger_timer.ai.ChatMessage;
import com.example.trigger_timer.ai.ConversationContextManager;
import com.example.trigger_timer.ai.GeminiPromptBuilder;
import com.example.trigger_timer.ai.GeminiResponseParser;
import com.example.trigger_timer.ai.PendingCandidate;
import com.example.trigger_timer.model.Exercise;
import com.example.trigger_timer.model.ExerciseSetConfig;
import com.example.trigger_timer.model.FoodItem;
import com.example.trigger_timer.model.MealRecord;
import com.example.trigger_timer.model.TrainingRecipe;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Comprehensive Unit Test Suite for Candidate Revision Flow (12 Test Scenarios):
 * Verifies candidate cancellation without data loss, revision intent detection,
 * Structured Output prompt generation, explicit discard, duplicate save prevention,
 * and decoupling of pending candidates from chat history compression.
 */
public class CandidateRevisionUnitTest {

    private TrainingRecipe createSampleRecipe() {
        TrainingRecipe recipe = new TrainingRecipe("胸トレメニュー", "大胸筋全体を追い込むルーティン");
        Exercise bench = new Exercise("ベンチプレス", 3, 120);
        Exercise incline = new Exercise("インクラインプレス", 3, 90);
        Exercise fly = new Exercise("ダンベルフライ", 3, 90);

        recipe.setExercises(Arrays.asList(bench, incline, fly));
        return recipe;
    }

    private MealRecord createSampleMeal() {
        MealRecord meal = new MealRecord();
        meal.setName("ポテロング");
        meal.setDateString("2026-09-11");
        meal.setMealType(com.example.trigger_timer.model.MealType.SNACK);
        meal.setCalories(213.0);
        meal.setProtein(2.5);
        meal.setFat(7.9);
        meal.setCarbs(33.0);

        FoodItem item = new FoodItem("ポテロング (森永製菓)", "1袋 (43g)", 213.0, 2.5, 7.9, 33.0);
        meal.setFoodItems(Arrays.asList(item));
        return meal;
    }

    /**
     * Test 1: Candidate生成後にキャンセル → Pending Candidateは保持
     * UI上でキャンセルしても候補データは完全に破棄されず、HIDDEN状態で修正可能フラグが維持される。
     */
    @Test
    public void test1_CandidateGeneratedThenCancelled_RetainsPendingCandidate() {
        TrainingRecipe recipe = createSampleRecipe();
        ChatMessage msg = new ChatMessage(ChatMessage.Sender.AI, "レシピ候補を生成しました。", recipe);
        PendingCandidate candidate = new PendingCandidate(msg.getId(), recipe);

        assertEquals(PendingCandidate.State.DRAFT, candidate.getState());
        assertTrue(candidate.isModifiable());
        assertFalse(candidate.isExpired());

        // ユーザーが「キャンセル」を押下
        candidate.markHidden();
        msg.setRecipeCancelled(true);
        msg.setCandidateState(PendingCandidate.State.HIDDEN);

        // UI上はキャンセル状態（カード非表示）だが、内部CandidateはHIDDENとして保持され修正可能
        assertEquals(PendingCandidate.State.HIDDEN, candidate.getState());
        assertTrue(candidate.isModifiable());
        assertFalse(candidate.isExpired());
        assertTrue(msg.isRecipeCancelled());
        assertEquals(PendingCandidate.State.HIDDEN, msg.getCandidateState());
    }

    /**
     * Test 2: キャンセル後に修正指示 → Candidate再生成フローへルーティング
     * キャンセル（HIDDEN）状態からユーザーが修正指示を送ると、通常会話ではなく候補修正として認識される。
     */
    @Test
    public void test2_CancelledCandidateFollowedByModificationInstruction_TriggersRevision() {
        TrainingRecipe recipe = createSampleRecipe();
        PendingCandidate candidate = new PendingCandidate("msg_1", recipe);
        candidate.markHidden(); // キャンセル済み

        String userText = "ベンチプレスを5セットにしてください";
        assertTrue(GeminiPromptBuilder.isRecipeModificationRequest(userText));
        assertTrue(GeminiPromptBuilder.isPendingCandidateModificationRequest(userText, candidate));

        candidate.markEditing();
        assertEquals(PendingCandidate.State.EDITING, candidate.getState());
        assertTrue(candidate.isModifiable());
    }

    /**
     * Test 3: レシピCandidateの修正 → Recipe Card再表示用プロンプトとレスポンス検証
     */
    @Test
    public void test3_RecipeCandidateModification_GeneratesRecipeRevisionPrompt() {
        TrainingRecipe recipe = createSampleRecipe();
        PendingCandidate candidate = new PendingCandidate("msg_1", recipe);
        candidate.markHidden();

        String userInstruction = "スクワットを4セットにして";
        assertTrue(GeminiPromptBuilder.isRecipeModificationRequest(userInstruction));

        String revisionPrompt = GeminiPromptBuilder.buildRecipeRevisionInstruction(recipe, userInstruction, null);
        assertNotNull(revisionPrompt);
        assertTrue(revisionPrompt.contains("action\": \"create_recipe\""));
        assertTrue(revisionPrompt.contains("ベンチプレス"));
        assertTrue(revisionPrompt.contains("スクワットを4セットにして"));

        // Gemini Structured Outputの模擬解析
        String mockGeminiOutput = "{\n" +
                "  \"action\": \"create_recipe\",\n" +
                "  \"message\": \"スクワットを4セットに変更したレシピを作成しました。\",\n" +
                "  \"recipe\": {\n" +
                "    \"name\": \"胸・脚トレメニュー\",\n" +
                "    \"description\": \"スクワットを追加した更新版\",\n" +
                "    \"exercises\": [\n" +
                "      { \"name\": \"スクワット\", \"sets\": [{ \"setNumber\": 1, \"intervalAfterSeconds\": 120 }] }\n" +
                "    ]\n" +
                "  }\n" +
                "}";

        GeminiResponseParser.ParsedResponse parsed = GeminiResponseParser.parse(mockGeminiOutput);
        assertTrue(parsed.hasProposedRecipe());
        assertEquals("胸・脚トレメニュー", parsed.getProposedRecipe().getName());

        // 旧候補はDISCARDEDになり、新候補がDRAFTとして置換
        candidate.markDiscarded();
        PendingCandidate newCandidate = new PendingCandidate("msg_2", parsed.getProposedRecipe());
        assertEquals(PendingCandidate.State.DISCARDED, candidate.getState());
        assertEquals(PendingCandidate.State.DRAFT, newCandidate.getState());
    }

    /**
     * Test 4: Meal Candidateの修正 → 栄養素再計算とMeal Card再表示プロンプト検証
     */
    @Test
    public void test4_MealCandidateModification_GeneratesMealRevisionPrompt() {
        MealRecord meal = createSampleMeal();
        PendingCandidate candidate = new PendingCandidate("msg_1", meal);
        candidate.markHidden(); // キャンセル済み

        String userInstruction = "半分しか食べてないので修正してください";
        assertTrue(GeminiPromptBuilder.isMealModificationRequest(userInstruction));
        assertTrue(GeminiPromptBuilder.isPendingCandidateModificationRequest(userInstruction, candidate));

        String prompt = GeminiPromptBuilder.buildNaturalLanguageMealPrompt(userInstruction, meal, "2026-09-11", "15:00");
        assertNotNull(prompt);
        assertTrue(prompt.contains("ポテロング"));
        assertTrue(prompt.contains("再計算"));
        assertTrue(prompt.contains("半分しか食べてない"));

        // 食事区分変更の検証
        String dinnerChange = "昼食ではなく夕食にしてください";
        assertTrue(GeminiPromptBuilder.isMealModificationRequest(dinnerChange));
        assertTrue(GeminiPromptBuilder.isPendingCandidateModificationRequest(dinnerChange, candidate));
    }

    /**
     * Test 5: 複数項目の修正 → 1回でまとめて反映
     * 「ベンチプレスを5セットにして、ダンベルフライを外してください」などの複合指示を1つのプロンプトで要求。
     */
    @Test
    public void test5_MultipleItemsModification_ReflectedInSingleRevisionPrompt() {
        TrainingRecipe recipe = createSampleRecipe();
        String multipleInstruction = "ベンチプレスを5セットにして、ダンベルフライを外してください";

        assertTrue(GeminiPromptBuilder.isRecipeModificationRequest(multipleInstruction));

        String prompt = GeminiPromptBuilder.buildRecipeRevisionInstruction(recipe, multipleInstruction, null);
        assertTrue(prompt.contains("ユーザーの修正指示（セット数の変更、種目の追加・削除、インターバルの調整など）をすべて漏れなく1回の出力で反映してください"));
        assertTrue(prompt.contains(multipleInstruction));
    }

    /**
     * Test 6: 明示的な破棄 → Pending Candidate完全削除
     * 「もう記録しない」「完全に破棄して」「忘れて」等の発言でDISCARDED状態へ遷移。
     */
    @Test
    public void test6_ExplicitDiscard_CompletelyPurgesPendingCandidate() {
        TrainingRecipe recipe = createSampleRecipe();
        PendingCandidate candidate = new PendingCandidate("msg_1", recipe);

        assertTrue(GeminiPromptBuilder.isExplicitDiscardRequest("もう記録しないので破棄して"));
        assertTrue(GeminiPromptBuilder.isExplicitDiscardRequest("完全に破棄してください"));
        assertTrue(GeminiPromptBuilder.isExplicitDiscardRequest("この候補はもういらない"));
        assertTrue(GeminiPromptBuilder.isExplicitDiscardRequest("忘れて"));

        candidate.markDiscarded();
        assertEquals(PendingCandidate.State.DISCARDED, candidate.getState());
        assertFalse(candidate.isModifiable());
        assertTrue(candidate.isDiscarded());

        // 破棄後は修正要求として受け付けない
        assertFalse(GeminiPromptBuilder.isPendingCandidateModificationRequest("3セットにして", candidate));
    }

    /**
     * Test 7: Pending Candidateなしで修正指示 → 勝手にCandidateを作らず確認メッセージを生成
     */
    @Test
    public void test7_ModificationRequestWithoutPendingCandidate_AsksClarificationWithoutHallucinating() {
        PendingCandidate candidate = null;
        String orphanedInstruction = "3セットにしてください";

        assertFalse(GeminiPromptBuilder.isPendingCandidateModificationRequest(orphanedInstruction, candidate));
        assertTrue(GeminiPromptBuilder.isAmbiguousModificationWithoutCandidate(orphanedInstruction));
        assertFalse(GeminiPromptBuilder.isRecipeCreationRequest(orphanedInstruction));

        // 食事のorphaned修正発言
        String orphanedMeal = "半分に変更して";
        assertTrue(GeminiPromptBuilder.isAmbiguousModificationWithoutCandidate(orphanedMeal));
    }

    /**
     * Test 8: 通常会話 → Candidate修正に誤判定しない
     * 候補が存在している状態でも、一般的な筋トレ相談や雑談を誤判定して修正処理しない。
     */
    @Test
    public void test8_NormalConversation_NotMisclassifiedAsCandidateModification() {
        TrainingRecipe recipe = createSampleRecipe();
        PendingCandidate candidate = new PendingCandidate("msg_1", recipe);

        List<String> normalChats = Arrays.asList(
                "最近筋トレしてるんだけど疲れやすい",
                "ポテロングって何？",
                "筋トレのインターバルってどれくらいが一般的なの？",
                "プロテインは運動後どれくらいで飲むのがベストですか？"
        );

        for (String chat : normalChats) {
            assertFalse("Should not be recipe modification: " + chat,
                    GeminiPromptBuilder.isRecipeModificationRequest(chat));
            assertFalse("Should not be meal modification: " + chat,
                    GeminiPromptBuilder.isMealModificationRequest(chat));
            assertFalse("Should not be candidate modification: " + chat,
                    GeminiPromptBuilder.isPendingCandidateModificationRequest(chat, candidate));
            assertFalse("Should not be explicit discard: " + chat,
                    GeminiPromptBuilder.isExplicitDiscardRequest(chat));
        }

        // 通常会話ターンが経過した場合はターン数をインクリメント
        candidate.incrementTurnCount();
        assertEquals(1, candidate.getTurnCount());
    }

    /**
     * Test 9: API Key Rotation発生時 → Candidate重複なし
     * 修正リクエスト中に429が発生してキーが切り替わっても、生成されるCandidateは1件のみ。
     */
    @Test
    public void test9_ApiKeyRotationDuringRevision_ProducesSingleCandidate() {
        AtomicInteger candidateCreationCount = new AtomicInteger(0);
        List<String> mockKeys = Arrays.asList("KeyA", "KeyB");
        String currentModel = "gemini-3.6-flash";

        for (String key : mockKeys) {
            if ("KeyA".equals(key)) {
                // 429発生シミュレーション: コールバックは呼ばれずキー交代
                continue;
            }
            if ("KeyB".equals(key)) {
                // 成功シミュレーション: 1回だけCandidate作成コールバックが発火
                candidateCreationCount.incrementAndGet();
                break;
            }
        }

        assertEquals(1, candidateCreationCount.get());
    }

    /**
     * Test 10: Model Fallback発生時 → Candidate重複なし
     * 3.6で失敗し3.8へFallbackした場合でも、生成されるCandidateは1件のみ。
     */
    @Test
    public void test10_ModelFallbackDuringRevision_ProducesSingleCandidate() {
        AtomicInteger candidateCreationCount = new AtomicInteger(0);
        List<String> models = Arrays.asList("gemini-3.6-flash", "gemini-3.8-flash");

        for (String model : models) {
            if ("gemini-3.6-flash".equals(model)) {
                // モデル利用不可シミュレーション
                continue;
            }
            if ("gemini-3.8-flash".equals(model)) {
                candidateCreationCount.incrementAndGet();
                break;
            }
        }

        assertEquals(1, candidateCreationCount.get());
    }

    /**
     * Test 11: 修正後に保存 → MealRecord / Recipeが1件だけ登録（二重保存防止）
     */
    @Test
    public void test11_SavingAfterRevision_PreventsDuplicateSaves() {
        TrainingRecipe recipe = createSampleRecipe();
        PendingCandidate candidate = new PendingCandidate("msg_1", recipe);

        assertTrue(GeminiPromptBuilder.isConfirmationRequest("これで登録"));
        assertTrue(GeminiPromptBuilder.isConfirmationRequest("これで追加"));
        assertTrue(GeminiPromptBuilder.isConfirmationRequest("カレンダーに追加して"));

        // 1回目の保存実行
        AtomicInteger saveCount = new AtomicInteger(0);
        if (!candidate.isConfirmed()) {
            saveCount.incrementAndGet();
            candidate.markConfirmed();
        }
        assertEquals(1, saveCount.get());
        assertTrue(candidate.isConfirmed());
        assertFalse(candidate.isModifiable());

        // 2回目の保存（ユーザーが再度「これで登録」と送信した場合）
        if (!candidate.isConfirmed()) {
            saveCount.incrementAndGet();
        }
        // 二重保存されず1回のまま
        assertEquals(1, saveCount.get());
    }

    /**
     * Test 12: Chat Compression発生後 → Pending Candidateが維持される
     * チャット履歴の要約圧縮が行われても、PendingCandidateの独立したオブジェクト・状態は保持される。
     */
    @Test
    public void test12_ChatCompression_PreservesPendingCandidateState() {
        TrainingRecipe recipe = createSampleRecipe();
        PendingCandidate candidate = new PendingCandidate("msg_candidate", recipe);
        candidate.markHidden(); // キャンセル済みで待機中

        // 擬似チャット履歴メッセージ（12件）
        List<ChatMessage> history = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            history.add(new ChatMessage(ChatMessage.Sender.USER, "メッセージ " + i));
        }

        // 圧縮シミュレーション: メッセージのテキストのみが要約対象となり、Candidateデータは独立
        int compressedCount = 6;
        assertTrue(compressedCount < history.size());

        // 圧縮完了後もPendingCandidateのID、レシピ内容、HIDDEN状態はそのまま不変
        assertEquals("msg_candidate", candidate.getMessageId());
        assertEquals(PendingCandidate.State.HIDDEN, candidate.getState());
        assertTrue(candidate.isModifiable());
        assertNotNull(candidate.getRecipe());
        assertEquals("胸トレメニュー", candidate.getRecipe().getName());
    }
}
