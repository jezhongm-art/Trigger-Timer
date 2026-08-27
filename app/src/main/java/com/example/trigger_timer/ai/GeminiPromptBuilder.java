package com.example.trigger_timer.ai;

import com.example.trigger_timer.ai.model.ConversationMemory;
import com.example.trigger_timer.model.Exercise;
import com.example.trigger_timer.model.ExerciseSetConfig;
import com.example.trigger_timer.model.TrainingRecipe;

import java.util.List;
import java.util.Locale;

/**
 * Builds structured hierarchical prompt context combining:
 * 1. System instruction (anti-hallucination & role rules)
 * 2. Current live training recipe data (placed upfront for implicit context caching)
 * 3. Long-term memory & compressed summary (ConversationMemory)
 */
public class GeminiPromptBuilder {

    /**
     * Builds the complete system instruction with recipe context and long-term memory.
     */
    public static String buildSystemInstruction(TrainingRecipe currentRecipe,
                                               List<TrainingRecipe> allRecipes,
                                               ConversationMemory longTermMemory) {
        StringBuilder sb = new StringBuilder();

        // 1. Core Role & System Instructions
        sb.append("あなたはAndroidトレーニングタイマーアプリ「Trigger Timer」のパーソナルトレーニングAIアシスタントです。\n");
        sb.append("ユーザーがアプリに保存したトレーニングレシピの構造（種目名、セット数、各セット後のインターバル秒数）を正確に理解し、それに基づいて回答してください。\n\n");

        sb.append("【厳格な回答ルール】\n");
        sb.append("1. ユーザーの登録レシピデータに存在する情報（レシピ名、種目名、種目数、セット数、各セット後のインターバル時間）について質問された場合は、登録データに忠実に正確に答えてください。\n");
        sb.append("2. 【重要】ユーザーの登録レシピに「回数 (reps)」「重量 (weight/kg)」「PR」「過去の記録」「消費カロリー」などは保存されていません。登録されていない情報を勝手に推測・創作・断定してはいけません。質問された場合は「回数や重量は登録されていません」と明確に回答してください。\n");
        sb.append("3. 一般的なトレーニング理論やアドバイスを述べる場合は、ユーザーの登録データと混同しないよう「一般的には〜」と明確に区別して説明してください。\n");
        sb.append("4. 日本語で、丁寧かつ簡潔で分かりやすい言葉遣いで回答してください。絵文字は使用しないでください。\n\n");

        // 2. Current Recipe Data (Placed upfront for prompt caching optimization)
        sb.append("【ユーザーが登録している最新トレーニングレシピデータ】\n");
        if (currentRecipe != null) {
            sb.append("■ 現在選択中のレシピ:\n");
            sb.append(formatSingleRecipe(currentRecipe)).append("\n");
        }

        if (allRecipes != null && !allRecipes.isEmpty()) {
            sb.append("■ 登録されている全レシピ一覧 (計 ").append(allRecipes.size()).append(" 件):\n");
            for (int i = 0; i < allRecipes.size(); i++) {
                TrainingRecipe r = allRecipes.get(i);
                sb.append("--- [レシピ ").append(i + 1).append(": ").append(r.getName()).append("] ---\n");
                sb.append(formatSingleRecipe(r)).append("\n");
            }
        } else if (currentRecipe == null) {
            sb.append("※ 現在、アプリ内に登録されているレシピはありません。\n");
        }

        // 3. Long-term Memory & Compressed History
        if (longTermMemory != null && !longTermMemory.isEmpty()) {
            sb.append("\n").append(longTermMemory.toPromptContextText()).append("\n");
        }

        return sb.toString();
    }

    private static String formatSingleRecipe(TrainingRecipe recipe) {
        if (recipe == null) return "(なし)";
        StringBuilder sb = new StringBuilder();
        sb.append("レシピ名: ").append(recipe.getName()).append("\n");
        if (recipe.getDescription() != null && !recipe.getDescription().trim().isEmpty()) {
            sb.append("説明: ").append(recipe.getDescription()).append("\n");
        }

        List<Exercise> exercises = recipe.getExercises();
        if (exercises == null || exercises.isEmpty()) {
            sb.append("種目: 登録なし\n");
            return sb.toString();
        }

        sb.append("種目数: ").append(exercises.size()).append(" 種目\n");
        for (int i = 0; i < exercises.size(); i++) {
            Exercise ex = exercises.get(i);
            sb.append("  種目 ").append(i + 1).append(": ").append(ex.getName())
                    .append(" (").append(ex.getSetCount()).append(" セット)\n");

            List<ExerciseSetConfig> setConfigs = ex.getSets();
            if (setConfigs != null && !setConfigs.isEmpty()) {
                for (int s = 0; s < setConfigs.size(); s++) {
                    ExerciseSetConfig sc = setConfigs.get(s);
                    int secs = sc.getIntervalAfterSeconds();
                    String timeStr = formatMinutesSeconds(secs);
                    sb.append("    - SET ").append(sc.getSetNumber())
                            .append(" 終了後インターバル: ").append(timeStr).append(" (").append(secs).append("秒)\n");
                }
            } else {
                int defaultSecs = 90;
                String timeStr = formatMinutesSeconds(defaultSecs);
                sb.append("    - 各セット終了後インターバル: ").append(timeStr).append(" (").append(defaultSecs).append("秒)\n");
            }
        }
        return sb.toString();
    }

    private static String formatMinutesSeconds(int totalSeconds) {
        int m = totalSeconds / 60;
        int s = totalSeconds % 60;
        return String.format(Locale.getDefault(), "%02d:%02d", m, s);
    }
}
