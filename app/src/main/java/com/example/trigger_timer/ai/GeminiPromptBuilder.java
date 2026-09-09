package com.example.trigger_timer.ai;

import com.example.trigger_timer.ai.model.ConversationMemory;
import com.example.trigger_timer.model.Exercise;
import com.example.trigger_timer.model.ExerciseSetConfig;
import com.example.trigger_timer.model.TrainingRecipe;

import java.util.List;

/**
 * Builds structured hierarchical prompt context for Gemini 3.8 Flash:
 * 1. Role & Anti-hallucination rules
 * 2. Separation of normal chat (plain text) and recipe creation (Structured Output JSON)
 * 3. Scoped recipe context:
 *    - NONE: Zero recipe data (no recipe section generated at all)
 *    - CURRENT_RECIPE / SELECTED_RECIPE: Single target recipe only
 * 4. Long-term memory & compressed summary
 */
public class GeminiPromptBuilder {

    /**
     * Determines whether the user message is requesting creation or suggestion of a workout recipe.
     */
    public static boolean isRecipeCreationRequest(String message) {
        if (message == null || message.trim().isEmpty()) return false;
        String lower = message.trim().toLowerCase();
        return (lower.contains("レシピ") && (lower.contains("作") || lower.contains("組") || lower.contains("提案") || lower.contains("作成") || lower.contains("生成") || lower.contains("追加") || lower.contains("考えて")))
                || (lower.contains("メニュー") && (lower.contains("作") || lower.contains("組") || lower.contains("提案") || lower.contains("作成") || lower.contains("生成") || lower.contains("考えて")))
                || (lower.contains("トレーニング") && (lower.contains("作") || lower.contains("組") || lower.contains("提案") || lower.contains("作成") || lower.contains("考えて")));
    }

    /**
     * Builds instruction prompt for food photo nutritional analysis using Structured Output JSON.
     */
    public static String buildFoodPhotoAnalysisPrompt(String userNote) {
        StringBuilder sb = new StringBuilder();
        sb.append("添付された食事の写真を解析し、料理名、食事区分（朝食/昼食/夕食/間食/その他）、および主要な栄養素（カロリー、PFC、可能なら食物繊維・糖質・塩分）を推定してください。\n\n");
        sb.append("【解析ルール】\n");
        sb.append("1. 写真から推定される食品ごとに、名前と推定分量（gや個数）、カロリー、タンパク質、脂質、炭水化物を計算してください。\n");
        sb.append("2. 写真からは調味料や調理油の正確な量、食材の正確な重量は分からないため、断定的な表現は避け、一般的な標準レシピに基づく『推定値』として計算してください。\n");
        sb.append("3. 写真から判別不能な栄養素や不明な項目は無理に創作せず null としてください。\n");
        sb.append("4. 絵文字は一切使用しないでください。\n");
        sb.append("5. 必ず以下のJSON形式のみを出力してください（Markdownコードブロックなし、プレーンなJSON形式）。\n\n");
        sb.append("{\n");
        sb.append("  \"action\": \"analyze_meal\",\n");
        sb.append("  \"message\": \"推定した食事の概要と栄養面のアドバイス（絵文字なし）\",\n");
        sb.append("  \"meal\": {\n");
        sb.append("    \"name\": \"推定される食事名\",\n");
        sb.append("    \"mealType\": \"LUNCH\",\n");
        sb.append("    \"calories\": 650.0,\n");
        sb.append("    \"protein\": 45.0,\n");
        sb.append("    \"fat\": 15.0,\n");
        sb.append("    \"carbohydrates\": 70.0,\n");
        sb.append("    \"fiber\": 4.5,\n");
        sb.append("    \"sugar\": 65.0,\n");
        sb.append("    \"salt\": 1.2,\n");
        sb.append("    \"estimationNote\": \"AIによる推定値です。調味料や正確な分量により前後します。\",\n");
        sb.append("    \"foodItems\": [\n");
        sb.append("      { \"name\": \"ご飯\", \"portion\": \"200g\", \"calories\": 330.0, \"protein\": 5.0, \"fat\": 0.6, \"carbohydrates\": 74.0 },\n");
        sb.append("      { \"name\": \"鶏胸肉\", \"portion\": \"150g\", \"calories\": 165.0, \"protein\": 34.5, \"fat\": 2.3, \"carbohydrates\": 0.0 }\n");
        sb.append("    ]\n");
        sb.append("  }\n");
        sb.append("}\n");

        if (userNote != null && !userNote.trim().isEmpty()) {
            sb.append("\n【ユーザーからの補足情報】\n").append(userNote.trim()).append("\nこの補足情報を優先して推定値を反映してください。\n");
        }
        return sb.toString();
    }

    /**
     * Builds the system instruction for normal text chat (backward-compatible overload).
     */
    public static String buildSystemInstruction(ContextScope scope,
                                                TrainingRecipe targetRecipe,
                                                ConversationMemory longTermMemory) {
        return buildSystemInstruction(scope, targetRecipe, longTermMemory, NutritionScope.NONE, null);
    }

    /**
     * Builds the system instruction for normal text chat with dual recipe and nutrition context support.
     */
    public static String buildSystemInstruction(ContextScope scope,
                                                TrainingRecipe targetRecipe,
                                                ConversationMemory longTermMemory,
                                                NutritionScope nutritionScope,
                                                String nutritionContextText) {
        StringBuilder sb = new StringBuilder();

        // 1. Core Role & System Instructions
        sb.append("あなたはトレーニングタイマーアプリ「Trigger Timer」のパーソナルトレーニング・栄養アドバイザーAIです（Gemini 3.8 Flash連携）。\n");
        if (scope == ContextScope.NONE && (nutritionScope == NutritionScope.NONE || nutritionContextText == null || nutritionContextText.isEmpty())) {
            sb.append("トレーニング理論、筋トレのフォーム、ウォーミングアップ、栄養、休養などについて専門的かつ分かりやすく回答を行ってください。\n\n");
        } else {
            sb.append("ユーザーが参照しているトレーニングレシピや食事記録の内容を正確に理解して回答を行ってください。\n\n");
        }

        sb.append("【回答ルール】\n");
        if (scope != ContextScope.NONE && targetRecipe != null) {
            sb.append("1. 参照レシピデータ（種目名、種目数、セット数、インターバル時間）の質問には、登録内容に忠実に正確に答えてください。\n");
        }
        sb.append("2. 【重要】アプリの筋トレタイマー記録には「回数 (reps)」「重量 (kg)」「PR」「過去記録」等は保存されていません。登録外の筋トレ情報を推測・創作してはいけません。質問されたら「回数や重量は登録されていません」と明答してください。\n");
        if (nutritionScope != NutritionScope.NONE && nutritionContextText != null && !nutritionContextText.isEmpty()) {
            sb.append("3. 【食事記録の参照】提供されている【参照中の食事記録データ】について質問された場合、その登録内容・推定値に忠実に正確に回答してください。登録されていない過去データや他日の食事を推測・創作してはいけません。\n");
        }
        sb.append("4. 一般論を述べる場合は「一般的には〜」と補足してください。絵文字は使用しないでください。\n");
        sb.append("5. 回答は自然な日本語テキストで丁寧かつ簡潔に出力してください（JSONなどのコード形式で出力しないでください）。\n\n");

        // 2. Scoped Recipe Context Data (Only when scope is NOT NONE and recipe is present)
        if (scope != ContextScope.NONE && targetRecipe != null) {
            sb.append("【参照中のトレーニングレシピデータ】\n");
            sb.append(formatCompactRecipe(targetRecipe)).append("\n");
        }

        // 3. Scoped Nutrition Context Data (Only when nutritionScope is NOT NONE and data exists)
        if (nutritionScope != NutritionScope.NONE && nutritionContextText != null && !nutritionContextText.isEmpty()) {
            sb.append("【参照中の食事記録データ】\n");
            sb.append(nutritionContextText.trim()).append("\n\n");
        }

        // 4. Long-term Memory & Compressed History
        if (longTermMemory != null && !longTermMemory.isEmpty()) {
            sb.append(longTermMemory.toPromptContextText()).append("\n");
        }

        return sb.toString();
    }

    /**
     * Builds the system instruction for recipe generation using Structured Output JSON.
     */
    public static String buildRecipeGenerationInstruction(ContextScope scope,
                                                          TrainingRecipe targetRecipe,
                                                          ConversationMemory longTermMemory) {
        StringBuilder sb = new StringBuilder();

        sb.append("あなたはトレーニングタイマーアプリ「Trigger Timer」のパーソナルトレーニングAIです（Gemini 3.8 Flash連携）。\n");
        sb.append("ユーザーの要望に合わせた最適なトレーニングレシピを設計し、指定のStructured Output JSON形式で出力してください。\n\n");

        sb.append("【作成ルール】\n");
        sb.append("1. アプリには「回数 (reps)」や「重量 (kg)」の概念はありません。「種目名」「セット数」「セット後の休憩インターバル秒数」のみを設定してください。\n");
        sb.append("2. 絵文字は一切使用しないでください。\n");
        sb.append("3. 出力は必ず以下のJSON形式のみを出力してください（Markdownのコードブロックなし、プレーンなJSON形式）。\n\n");

        sb.append("{\n");
        sb.append("  \"action\": \"create_recipe\",\n");
        sb.append("  \"message\": \"作成したレシピの概要やポイントの解説文（絵文字なし）\",\n");
        sb.append("  \"recipe\": {\n");
        sb.append("    \"name\": \"レシピ名\",\n");
        sb.append("    \"description\": \"説明文\",\n");
        sb.append("    \"exercises\": [\n");
        sb.append("      {\n");
        sb.append("        \"name\": \"種目名\",\n");
        sb.append("        \"sets\": [\n");
        sb.append("          { \"setNumber\": 1, \"intervalAfterSeconds\": 120 },\n");
        sb.append("          { \"setNumber\": 2, \"intervalAfterSeconds\": 120 }\n");
        sb.append("        ]\n");
        sb.append("      }\n");
        sb.append("    ]\n");
        sb.append("  }\n");
        sb.append("}\n\n");

        // Scoped Recipe Context Data (if referencing another recipe as baseline)
        if (scope != ContextScope.NONE && targetRecipe != null) {
            sb.append("【ベースとなる参照中のトレーニングレシピデータ】\n");
            sb.append(formatCompactRecipe(targetRecipe)).append("\n");
        }

        // Long-term Memory & Compressed History
        if (longTermMemory != null && !longTermMemory.isEmpty()) {
            sb.append(longTermMemory.toPromptContextText()).append("\n");
        }

        return sb.toString();
    }

    /**
     * Formats a single recipe into a high-density, token-efficient, compact text representation.
     */
    private static String formatCompactRecipe(TrainingRecipe recipe) {
        if (recipe == null) return "";
        StringBuilder sb = new StringBuilder();
        String name = (recipe.getName() != null && !recipe.getName().trim().isEmpty()) ? recipe.getName() : "名称未設定";
        List<Exercise> exercises = recipe.getExercises();
        int exCount = (exercises != null) ? exercises.size() : 0;
        int totalSets = recipe.getTotalSets();

        sb.append("■ レシピ名: 「").append(name).append("」 (")
                .append(exCount).append("種目 / 計").append(totalSets).append("セット)");

        if (recipe.getDescription() != null && !recipe.getDescription().trim().isEmpty()) {
            sb.append(" [概要: ").append(recipe.getDescription().trim()).append("]");
        }
        sb.append("\n");

        if (exercises == null || exercises.isEmpty()) {
            sb.append("  (種目登録なし)\n");
            return sb.toString();
        }

        for (int i = 0; i < exercises.size(); i++) {
            Exercise ex = exercises.get(i);
            if (ex == null) continue;
            String exName = (ex.getName() != null && !ex.getName().trim().isEmpty()) ? ex.getName() : "種目" + (i + 1);
            int setCount = ex.getSetCount();

            sb.append("  • ").append(exName).append(": ").append(setCount).append("セット (休憩: ");

            List<ExerciseSetConfig> sets = ex.getSets();
            if (sets != null && !sets.isEmpty()) {
                boolean allSame = true;
                int firstInterval = sets.get(0).getIntervalAfterSeconds();
                for (int s = 1; s < sets.size(); s++) {
                    if (sets.get(s).getIntervalAfterSeconds() != firstInterval) {
                        allSame = false;
                        break;
                    }
                }

                if (allSame) {
                    sb.append(formatTimeCompact(firstInterval)).append("均一");
                } else {
                    for (int s = 0; s < sets.size(); s++) {
                        ExerciseSetConfig sc = sets.get(s);
                        sb.append(formatTimeCompact(sc.getIntervalAfterSeconds()));
                        if (s < sets.size() - 1) sb.append(", ");
                    }
                }
            } else {
                sb.append("1分30秒均一");
            }
            sb.append(")\n");
        }
        return sb.toString();
    }

    private static String formatTimeCompact(int totalSeconds) {
        if (totalSeconds < 0) totalSeconds = 0;
        int m = totalSeconds / 60;
        int s = totalSeconds % 60;
        if (m > 0 && s > 0) {
            return m + "分" + s + "秒";
        } else if (m > 0) {
            return m + "分";
        } else {
            return s + "秒";
        }
    }
}
