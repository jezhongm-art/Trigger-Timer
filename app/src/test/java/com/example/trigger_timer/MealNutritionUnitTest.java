package com.example.trigger_timer;

import com.example.trigger_timer.ai.GeminiResponseParser;
import com.example.trigger_timer.ai.NutritionContextCompressor;
import com.example.trigger_timer.model.DailyNutritionSummary;
import com.example.trigger_timer.model.FoodItem;
import com.example.trigger_timer.model.MealRecord;
import com.example.trigger_timer.model.MealType;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying:
 * 1. MealRecord & FoodItem creation, totals recalculation, and JSON serialization.
 * 2. DailyNutritionSummary aggregation (complete data vs partial/unknown null values).
 * 3. NutritionContextCompressor compact formatting, token safety, and context boundaries.
 * 4. GeminiResponseParser meal JSON extraction.
 */
public class MealNutritionUnitTest {

    @Test
    public void testFoodItemAndMealRecordTotals() {
        FoodItem item1 = new FoodItem("鶏胸肉", "150g", 248.0, 46.5, 3.8, 0.0);
        FoodItem item2 = new FoodItem("白米", "200g", 336.0, 5.0, 0.6, 74.2);

        MealRecord meal = new MealRecord("2026-09-09", System.currentTimeMillis(), MealType.LUNCH);
        meal.setFoodItems(Arrays.asList(item1, item2));
        meal.recalculateTotals();

        assertEquals(584.0, meal.getCalories(), 0.01);
        assertEquals(51.5, meal.getProtein(), 0.01);
        assertEquals(4.4, meal.getFat(), 0.01);
        assertEquals(74.2, meal.getCarbs(), 0.01);
    }

    @Test
    public void testMealRecordJsonSerialization() throws Exception {
        FoodItem item = new FoodItem("プロテインシェイク", "1杯", 120.0, 24.0, 1.5, 3.0);
        MealRecord meal = new MealRecord("test-meal-123", "2026-09-09", 1700000000000L, MealType.SNACK,
                "プロテイン", "", 120.0, 24.0, 1.5, 3.0, null, null, null, "水割りプロテイン1スクープ", false);
        meal.setFoodItems(Collections.singletonList(item));

        JSONObject json = meal.toJson();
        assertEquals("test-meal-123", json.getString("id"));
        assertEquals("2026-09-09", json.getString("dateString"));
        assertEquals("SNACK", json.getString("mealType"));
        assertEquals(120.0, json.getDouble("calories"), 0.01);

        MealRecord restored = MealRecord.fromJson(json);
        assertNotNull(restored);
        assertEquals("test-meal-123", restored.getId());
        assertEquals("2026-09-09", restored.getDateString());
        assertEquals(MealType.SNACK, restored.getMealType());
        assertEquals(120.0, restored.getCalories(), 0.01);
        assertEquals(1, restored.getFoodItems().size());
        assertEquals("プロテインシェイク", restored.getFoodItems().get(0).getName());
    }

    @Test
    public void testDailyNutritionSummaryAggregation() {
        MealRecord breakfast = new MealRecord("2026-09-09", 1000L, MealType.BREAKFAST);
        breakfast.setCalories(400.0);
        breakfast.setProtein(20.0);
        breakfast.setFat(10.0);
        breakfast.setCarbs(50.0);

        MealRecord lunch = new MealRecord("2026-09-09", 2000L, MealType.LUNCH);
        lunch.setCalories(700.0);
        lunch.setProtein(40.0);
        lunch.setFat(20.0);
        lunch.setCarbs(80.0);

        DailyNutritionSummary summary = DailyNutritionSummary.calculate("2026-09-09", Arrays.asList(breakfast, lunch));
        assertEquals("2026-09-09", summary.getDateString());
        assertEquals(2, summary.getMealCount());
        assertEquals(1100.0, summary.getTotalCalories(), 0.01);
        assertEquals(60.0, summary.getTotalProtein(), 0.01);
        assertEquals(30.0, summary.getTotalFat(), 0.01);
        assertEquals(130.0, summary.getTotalCarbs(), 0.01);
        assertFalse(summary.hasIncompleteData());
    }

    @Test
    public void testDailyNutritionSummaryWithUnknownNutrients() {
        // Unknown or missing nutrients must NOT be arbitrarily forced to 0
        MealRecord mealWithMissingProtein = new MealRecord("2026-09-09", 1000L, MealType.OTHER);
        mealWithMissingProtein.setCalories(300.0);
        mealWithMissingProtein.setProtein(null); // Unknown protein
        mealWithMissingProtein.setFat(10.0);
        mealWithMissingProtein.setCarbs(40.0);

        DailyNutritionSummary summary = DailyNutritionSummary.calculate("2026-09-09", Collections.singletonList(mealWithMissingProtein));
        assertEquals(300.0, summary.getTotalCalories(), 0.01);
        assertNull(summary.getTotalProtein());
        assertEquals(10.0, summary.getTotalFat(), 0.01);
        assertEquals(40.0, summary.getTotalCarbs(), 0.01);
        assertTrue(summary.hasIncompleteData());
    }

    @Test
    public void testNutritionContextCompressorFormat() {
        MealRecord meal = new MealRecord("2026-09-09", 1000L, MealType.DINNER);
        meal.setCalories(650.0);
        meal.setProtein(35.0);
        meal.setFat(15.0);
        meal.setCarbs(85.0);
        meal.setEstimationNote("外食の定食");
        FoodItem item = new FoodItem("豚生姜焼き定食", "1人前", 650.0, 35.0, 15.0, 85.0);
        meal.setFoodItems(Collections.singletonList(item));

        DailyNutritionSummary summary = DailyNutritionSummary.calculate("2026-09-09", Collections.singletonList(meal));
        String contextText = NutritionContextCompressor.formatMealRecordsCompact("2026-09-09", Collections.singletonList(meal));

        assertNotNull(contextText);
        assertTrue(contextText.contains("【2026-09-09 食事記録 (アプリ登録・AI推定値)】"));
        assertTrue(contextText.contains("約650kcal"));
        assertTrue(contextText.contains("P:35.0g"));
        assertTrue(contextText.contains("夕食"));
        assertTrue(contextText.contains("豚生姜焼き定食"));
        // Ensure database IDs or raw internal object representations are stripped
        assertFalse(contextText.contains("test-meal"));
        assertFalse(contextText.contains("recordId"));
    }

    @Test
    public void testGeminiResponseParserAnalyzeMeal() {
        String aiJsonResponse = "```json\n" +
                "{\n" +
                "  \"action\": \"analyze_meal\",\n" +
                "  \"reply\": \"美味しそうなチキンステーキですね！高タンパクでトレーニング後に最適です。\",\n" +
                "  \"meal\": {\n" +
                "    \"meal_type\": \"DINNER\",\n" +
                "    \"foods\": [\n" +
                "      {\"name\": \"チキンステーキ\", \"portion\": \"200g\", \"calories\": 360, \"protein\": 42.0, \"fat\": 18.0, \"carbs\": 2.0},\n" +
                "      {\"name\": \"ブロッコリー\", \"portion\": \"80g\", \"calories\": 27, \"protein\": 3.5, \"fat\": 0.4, \"carbs\": 4.2}\n" +
                "    ],\n" +
                "    \"calories\": 387,\n" +
                "    \"protein\": 45.5,\n" +
                "    \"fat\": 18.4,\n" +
                "    \"carbs\": 6.2,\n" +
                "    \"note\": \"鶏皮付き、グリル調理を想定した推定値です\"\n" +
                "  }\n" +
                "}\n" +
                "```";

        GeminiResponseParser.ParsedResponse parsed = GeminiResponseParser.parse(aiJsonResponse);
        assertNotNull(parsed);
        assertEquals(GeminiResponseParser.ACTION_ANALYZE_MEAL, parsed.getAction());
        assertTrue(parsed.hasProposedMealRecord());

        MealRecord meal = parsed.getProposedMealRecord();
        assertNotNull(meal);
        assertEquals(MealType.DINNER, meal.getMealType());
        assertEquals(387.0, meal.getCalories(), 0.01);
        assertEquals(45.5, meal.getProtein(), 0.01);
        assertEquals(2, meal.getFoodItems().size());
        assertEquals("チキンステーキ", meal.getFoodItems().get(0).getName());
        assertEquals("ブロッコリー", meal.getFoodItems().get(1).getName());
    }

    @Test
    public void testIsMealLogRequestIntentDetection() {
        // True eating statements
        assertTrue(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealLogRequest("間食にポテロングを食べました"));
        assertTrue(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealLogRequest("ポテロングを食べた"));
        assertTrue(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealLogRequest("朝食に納豆ご飯を食べました"));
        assertTrue(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealLogRequest("昼にセブンのサラダチキン食べた"));
        assertTrue(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealLogRequest("プロテインを飲みました"));
        assertTrue(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealLogRequest("夜ご飯にステーキを食べました"));
        assertTrue(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealLogRequest("間食にポテロング"));

        // False: Nutrition questions (without eating verb)
        assertFalse(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealLogRequest("ポテロングって何カロリー？"));
        assertFalse(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealLogRequest("ポテロングのカロリー教えて"));
        assertFalse(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealLogRequest("サラダチキンってPFCどうなってる？"));

        // False: Purchase/shopping statements
        assertFalse(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealLogRequest("ポテロングを買いました"));
        assertFalse(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealLogRequest("コンビニでサラダチキンを購入した"));

        // False: Future plans/wishes
        assertFalse(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealLogRequest("ポテロングを食べようと思っている"));
        assertFalse(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealLogRequest("サラダチキンを食べたい"));

        // False: Recipe creation
        assertFalse(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealLogRequest("背中のトレーニングレシピを作って"));
    }

    @Test
    public void testIsMealConfirmationRequest() {
        assertTrue(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealConfirmationRequest("追加して"));
        assertTrue(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealConfirmationRequest("追加してください"));
        assertTrue(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealConfirmationRequest("登録して"));
        assertTrue(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealConfirmationRequest("保存して"));
        assertTrue(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealConfirmationRequest("これでOK"));
        assertTrue(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealConfirmationRequest("はい"));
        assertTrue(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealConfirmationRequest("カレンダーに追加して"));
        assertTrue(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealConfirmationRequest("カレンダーに保存して"));

        assertFalse(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealConfirmationRequest("ポテロング"));
        assertFalse(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealConfirmationRequest("こんにちは"));
    }

    @Test
    public void testIsMealModificationRequest() {
        assertTrue(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealModificationRequest("ごめん、半分しか食べてない"));
        assertTrue(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealModificationRequest("1/2にした"));
        assertTrue(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealModificationRequest("残した"));
        assertTrue(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealModificationRequest("じゃなくてサラダチキンに変更"));

        assertFalse(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealModificationRequest("こんにちは"));
        assertFalse(com.example.trigger_timer.ai.GeminiPromptBuilder.isMealModificationRequest("ありがとう"));
    }

    @Test
    public void testNaturalLanguageMealPromptAndParser() {
        String prompt = com.example.trigger_timer.ai.GeminiPromptBuilder.buildNaturalLanguageMealPrompt(
                "間食にポテロングを食べました", null, "2026-09-09", "16:00"
        );
        assertNotNull(prompt);
        assertTrue(prompt.contains("2026-09-09"));
        assertTrue(prompt.contains("OFFICIAL_PRODUCT_INFO"));
        assertTrue(prompt.contains("間食にポテロングを食べました"));

        String mockAiResponse = "{\n" +
                "  \"action\": \"analyze_meal\",\n" +
                "  \"message\": \"森永製菓 ポテロング（1袋43g）の栄養成分を推定しました。\",\n" +
                "  \"meal\": {\n" +
                "    \"name\": \"ポテロング\",\n" +
                "    \"dateString\": \"2026-09-09\",\n" +
                "    \"mealType\": \"SNACK\",\n" +
                "    \"calories\": 213.0,\n" +
                "    \"protein\": 2.5,\n" +
                "    \"fat\": 7.9,\n" +
                "    \"carbohydrates\": 33.0,\n" +
                "    \"sourceType\": \"OFFICIAL_PRODUCT_INFO\",\n" +
                "    \"foodItems\": [\n" +
                "      { \"name\": \"ポテロング (森永製菓)\", \"portion\": \"1袋 (43g)\", \"calories\": 213.0, \"protein\": 2.5, \"fat\": 7.9, \"carbohydrates\": 33.0 }\n" +
                "    ]\n" +
                "  }\n" +
                "}";

        GeminiResponseParser.ParsedResponse parsed = GeminiResponseParser.parse(mockAiResponse);
        assertNotNull(parsed);
        assertTrue(parsed.hasProposedMealRecord());
        MealRecord meal = parsed.getProposedMealRecord();
        assertEquals("ポテロング", meal.getName());
        assertEquals("2026-09-09", meal.getDateString());
        assertEquals(MealType.SNACK, meal.getMealType());
        assertEquals(213.0, meal.getCalories(), 0.01);
        assertEquals("OFFICIAL_PRODUCT_INFO", meal.getSourceType());
        assertEquals(1, meal.getFoodItems().size());
        assertEquals("1袋 (43g)", meal.getFoodItems().get(0).getPortion());
    }

    @Test
    public void testAmbiguousMealClarificationParser() {
        String mockClarificationResponse = "{\n" +
                "  \"action\": \"chat\",\n" +
                "  \"message\": \"何のお菓子をどれくらいの量召し上がりましたか？商品名を教えていただければ、食事記録の候補を作成します。\"\n" +
                "}";

        GeminiResponseParser.ParsedResponse parsed = GeminiResponseParser.parse(mockClarificationResponse);
        assertNotNull(parsed);
        assertFalse(parsed.hasProposedMealRecord());
        assertEquals(GeminiResponseParser.ParsedResponse.ACTION_CHAT, parsed.getAction());
        assertTrue(parsed.getMessageText().contains("何のお菓子をどれくらいの量"));
    }

    private MealRecord createDetailedMeal() {
        MealRecord meal = new MealRecord();
        meal.setName("鶏むね定食");
        meal.addFoodItem(new FoodItem("ご飯", "200g", 330.0, 5.0, 0.6, 74.0));
        meal.addFoodItem(new FoodItem("鶏胸肉", "150g", 165.0, 34.5, 2.3, 0.0));
        return meal;
    }

    @Test
    public void testMealRecordCreateCopyIsDeep() {
        MealRecord original = createDetailedMeal();
        MealRecord copy = original.createCopy();

        assertEquals(original.getId(), copy.getId());
        assertEquals(original.getName(), copy.getName());
        assertEquals(2, copy.getFoodItems().size());
        assertTrue(copy.getFoodItems() != original.getFoodItems());
        assertTrue(copy.getFoodItems().get(0) != original.getFoodItems().get(0));
        assertEquals("200g", copy.getFoodItems().get(0).getPortion());
        assertEquals(330.0, copy.getFoodItems().get(0).getCalories(), 0.001);

        copy.getFoodItems().get(0).setCalories(999.0);
        copy.getFoodItems().clear();
        copy.setName("変更後");
        assertEquals(2, original.getFoodItems().size());
        assertEquals(330.0, original.getFoodItems().get(0).getCalories(), 0.001);
        assertEquals("鶏むね定食", original.getName());
    }

    @Test
    public void testFormatInitialFoodNotesNeverReturnsPlaceholder() {
        MealRecord empty = new MealRecord();
        assertEquals("食品明細なし", empty.getFoodItemsSummary());
        assertEquals("", com.example.trigger_timer.ui.dialog.MealEditDialog.formatInitialFoodNotes(empty));
        assertEquals("", com.example.trigger_timer.ui.dialog.MealEditDialog.formatInitialFoodNotes(null));
        assertEquals("ご飯 (200g)、鶏胸肉 (150g)",
                com.example.trigger_timer.ui.dialog.MealEditDialog.formatInitialFoodNotes(createDetailedMeal()));
    }

    @Test
    public void testApplyFoodNotesUpdateUnchangedKeepsDetails() {
        MealRecord meal = createDetailedMeal();
        String initial = com.example.trigger_timer.ui.dialog.MealEditDialog.formatInitialFoodNotes(meal);

        com.example.trigger_timer.ui.dialog.MealEditDialog.applyFoodNotesUpdate(meal, initial, initial);

        assertEquals(2, meal.getFoodItems().size());
        FoodItem rice = meal.getFoodItems().get(0);
        assertEquals("200g", rice.getPortion());
        assertEquals(330.0, rice.getCalories(), 0.001);
        assertEquals(5.0, rice.getProtein(), 0.001);
        assertEquals(0.6, rice.getFat(), 0.001);
        assertEquals(74.0, rice.getCarbohydrates(), 0.001);
    }

    @Test
    public void testApplyFoodNotesUpdateAddKeepsExistingNutrients() {
        MealRecord meal = createDetailedMeal();
        String initial = com.example.trigger_timer.ui.dialog.MealEditDialog.formatInitialFoodNotes(meal);

        com.example.trigger_timer.ui.dialog.MealEditDialog.applyFoodNotesUpdate(
                meal, initial, initial + "、味噌汁、食品明細なし");

        assertEquals(3, meal.getFoodItems().size());
        assertEquals(330.0, meal.getFoodItems().get(0).getCalories(), 0.001);
        assertEquals(34.5, meal.getFoodItems().get(1).getProtein(), 0.001);
        FoodItem added = meal.getFoodItems().get(2);
        assertEquals("味噌汁", added.getName());
        assertNull(added.getCalories());

        // Removing an item and clearing the field
        com.example.trigger_timer.ui.dialog.MealEditDialog.applyFoodNotesUpdate(meal, "x", "鶏胸肉");
        assertEquals(1, meal.getFoodItems().size());
        assertEquals("150g", meal.getFoodItems().get(0).getPortion());
        com.example.trigger_timer.ui.dialog.MealEditDialog.applyFoodNotesUpdate(meal, "x", "");
        assertTrue(meal.getFoodItems().isEmpty());
    }
}
