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
     * Builds the system instruction for normal text chat (plain text response, no JSON schema forced).
     */
    public static String buildSystemInstruction(ContextScope scope,
                                                TrainingRecipe targetRecipe,
                                                ConversationMemory longTermMemory) {
        StringBuilder sb = new StringBuilder();

        // 1. Core Role & System Instructions
        sb.append("あなたはトレーニングタイマーアプリ「Trigger Timer」のパーソナルトレーニングAIです（Gemini 3.8 Flash連携）。\n");
        if (scope == ContextScope.NONE) {
            sb.append("トレーニング理論、筋トレのフォーム、ウォーミングアップ、栄養、休養などについて専門的かつ分かりやすく回答を行ってください。\n\n");
        } else {
            sb.append("ユーザーが参照しているトレーニングレシピの構造（種目名、セット数、インターバル秒数）を正確に理解して回答を行ってください。\n\n");
        }

        sb.append("【回答ルール】\n");
        if (scope != ContextScope.NONE && targetRecipe != null) {
            sb.append("1. 参照レシピデータ（種目名、種目数、セット数、インターバル時間）の質問には、登録内容に忠実に正確に答えてください。\n");
        }
        sb.append("2. 【重要】アプリには「回数 (reps)」「重量 (kg)」「PR」「過去記録」「カロリー」等は保存されていません。登録外の情報を推測・創作してはいけません。質問されたら「回数や重量は登録されていません」と明答してください。\n");
        sb.append("3. 一般論を述べる場合は「一般的には〜」と補足してください。絵文字は使用しないでください。\n");
        sb.append("4. 回答は自然な日本語テキストで丁寧かつ簡潔に出力してください（JSONなどのコード形式で出力しないでください）。\n\n");

        // 2. Scoped Recipe Context Data (Only when scope is NOT NONE and recipe is present)
        if (scope != ContextScope.NONE && targetRecipe != null) {
            sb.append("【参照中のトレーニングレシピデータ】\n");
            sb.append(formatCompactRecipe(targetRecipe)).append("\n");
        }

        // 3. Long-term Memory & Compressed History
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
