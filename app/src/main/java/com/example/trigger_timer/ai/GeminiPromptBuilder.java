package com.example.trigger_timer.ai;

import com.example.trigger_timer.ai.model.ConversationMemory;
import com.example.trigger_timer.model.Exercise;
import com.example.trigger_timer.model.ExerciseSetConfig;
import com.example.trigger_timer.model.TrainingRecipe;

import java.util.List;

/**
 * Builds structured hierarchical prompt context for Gemini 3.7 Flash:
 * 1. Role & Anti-hallucination rules
 * 2. Structured Output JSON schema instruction for chat vs. recipe creation
 * 3. Scoped recipe context (CURRENT_RECIPE: single active recipe vs. NONE: zero recipe data)
 * 4. Long-term memory & compressed summary
 */
public class GeminiPromptBuilder {

    /**
     * Builds the complete system instruction based on the active reference mode (CURRENT_RECIPE or NONE).
     */
    public static String buildSystemInstruction(ContextScope scope,
                                               TrainingRecipe currentRecipe,
                                               ConversationMemory longTermMemory) {
        StringBuilder sb = new StringBuilder();

        // 1. Core Role & System Instructions
        sb.append("あなたはトレーニングタイマーアプリ「Trigger Timer」のパーソナルトレーニングAIです。\n");
        if (scope == ContextScope.CURRENT_RECIPE) {
            sb.append("ユーザーが現在選択しているトレーニングレシピの構造（種目名、セット数、インターバル秒数）を正確に理解して回答や新規レシピ提案を行ってください。\n\n");
        } else {
            sb.append("トレーニング理論、筋トレのフォーム、ウォーミングアップ、栄養、休養などについて専門的かつ分かりやすく回答を行ってください。\n\n");
        }

        sb.append("【回答ルール】\n");
        if (scope == ContextScope.CURRENT_RECIPE) {
            sb.append("1. 選択中レシピデータ（種目名、種目数、セット数、インターバル時間）の質問には、登録内容に忠実に正確に答えてください。\n");
        }
        sb.append("2. 【重要】アプリには「回数 (reps)」「重量 (kg)」「PR」「過去記録」「カロリー」等は保存されていません。登録外の情報を推測・創作してはいけません。質問されたら「回数や重量は登録されていません」と明答してください。\n");
        sb.append("3. 一般論を述べる場合は「一般的には〜」と補足してください。絵文字は使用しないでください。\n\n");

        // 2. Structured Output Instructions (Chat vs Recipe Creation)
        sb.append("【出力形式（Structured JSON Schema）】\n");
        sb.append("必ず以下のJSON形式のみを出力してください。\n\n");
        sb.append("A. 通常の会話・質問・アドバイス・解説の場合:\n");
        sb.append("{\n");
        sb.append("  \"action\": \"chat\",\n");
        sb.append("  \"message\": \"ユーザーへの丁寧な回答文（絵文字なし）\"\n");
        sb.append("}\n\n");
        sb.append("B. レシピの作成・提案を依頼された場合:\n");
        sb.append("{\n");
        sb.append("  \"action\": \"create_recipe\",\n");
        sb.append("  \"message\": \"作成したレシピの概要やポイントの案内文\",\n");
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

        // 3. Scoped Recipe Context Data
        if (scope == ContextScope.CURRENT_RECIPE) {
            sb.append("【現在選択中のトレーニングレシピデータ】\n");
            if (currentRecipe != null) {
                sb.append(formatCompactRecipe(currentRecipe)).append("\n");
            } else {
                sb.append("※ 現在選択されているレシピはありません。一般的なトレーニング理論に基づいて回答してください。\n\n");
            }
        } else {
            // Mode: NONE (Zero recipe data injected)
            sb.append("【参照モード】\n");
            sb.append("※ 現在は「レシピを参照しない（一般会話）」モードです。特定のレシピデータに依存せず、一般的なトレーニング理論やアドバイスを提供してください。\n\n");
        }

        // 4. Long-term Memory & Compressed History
        if (longTermMemory != null && !longTermMemory.isEmpty()) {
            sb.append(longTermMemory.toPromptContextText()).append("\n");
        }

        return sb.toString();
    }

    /**
     * Formats a single recipe into a high-density, token-efficient, compact text representation.
     */
    private static String formatCompactRecipe(TrainingRecipe recipe) {
        if (recipe == null) return "(なし)";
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
