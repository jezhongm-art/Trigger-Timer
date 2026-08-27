package com.example.trigger_timer.ai;

import com.example.trigger_timer.ai.model.ConversationMemory;
import com.example.trigger_timer.model.Exercise;
import com.example.trigger_timer.model.ExerciseSetConfig;
import com.example.trigger_timer.model.TrainingRecipe;

import java.util.List;
import java.util.Locale;

/**
 * Builds structured hierarchical prompt context for Gemini 3.7 Flash:
 * 1. Role & Anti-hallucination rules
 * 2. Structured Output JSON schema instruction for chat vs. recipe creation
 * 3. Live training recipe data based on selected ContextScope (CURRENT_RECIPE vs. ALL_RECIPES)
 * 4. Long-term memory & compressed summary
 */
public class GeminiPromptBuilder {

    /**
     * Builds the complete system instruction with recipe context, long-term memory, and structured output rules.
     */
    public static String buildSystemInstruction(ContextScope scope,
                                               TrainingRecipe currentRecipe,
                                               List<TrainingRecipe> allRecipes,
                                               ConversationMemory longTermMemory) {
        StringBuilder sb = new StringBuilder();

        // 1. Core Role & System Instructions
        sb.append("あなたはAndroidトレーニングタイマーアプリ「Trigger Timer」のパーソナルトレーニングAIアシスタントです。\n");
        sb.append("ユーザーがアプリに保存したトレーニングレシピの構造（種目名、セット数、各セット後のインターバル秒数）を正確に理解し、それに基づいて回答や新規レシピ提案を行ってください。\n\n");

        sb.append("【厳格な回答ルール】\n");
        sb.append("1. ユーザーの登録レシピデータに存在する情報（レシピ名、種目名、種目数、セット数、各セット後のインターバル時間）について質問された場合は、登録データに忠実に正確に答えてください。\n");
        sb.append("2. 【重要】ユーザーの登録レシピに「回数 (reps)」「重量 (weight/kg)」「PR」「過去の記録」「消費カロリー」などは保存されていません。登録されていない情報を勝手に推測・創作・断定してはいけません。質問された場合は「回数や重量は登録されていません」と明確に回答してください。\n");
        sb.append("3. 一般的なトレーニング理論やアドバイスを述べる場合は、ユーザーの登録データと混同しないよう「一般的には〜」と明確に区別して説明してください。\n");
        sb.append("4. 日本語で、丁寧かつ簡潔で分かりやすい言葉遣いで回答してください。絵文字は使用しないでください。\n\n");

        // 2. Structured Output Instructions (Chat vs Recipe Creation)
        sb.append("【出力形式（Structured JSON Schema）】\n");
        sb.append("すべての回答は必ず以下のJSON形式（Markdownのコードブロックなし、プレーンなJSON）のみを出力してください。\n\n");
        sb.append("A. 通常の会話・質問・アドバイス・比較の場合:\n");
        sb.append("{\n");
        sb.append("  \"action\": \"chat\",\n");
        sb.append("  \"message\": \"ユーザーへの丁寧な回答文（絵文字なし）\"\n");
        sb.append("}\n\n");
        sb.append("B. ユーザーから「メニューを作って」「レシピを作成して」「懸垂とスクワットのルーティンを提案して」等、レシピの作成・提案を依頼された場合:\n");
        sb.append("{\n");
        sb.append("  \"action\": \"create_recipe\",\n");
        sb.append("  \"message\": \"作成したレシピの概要やポイントの案内文\",\n");
        sb.append("  \"recipe\": {\n");
        sb.append("    \"name\": \"レシピ名（例: 背中強化トレーニング）\",\n");
        sb.append("    \"description\": \"説明文（例: 懸垂とダンベルロウを中心とした構成）\",\n");
        sb.append("    \"exercises\": [\n");
        sb.append("      {\n");
        sb.append("        \"name\": \"種目名（例: 懸垂）\",\n");
        sb.append("        \"sets\": [\n");
        sb.append("          { \"setNumber\": 1, \"intervalAfterSeconds\": 120 },\n");
        sb.append("          { \"setNumber\": 2, \"intervalAfterSeconds\": 120 },\n");
        sb.append("          { \"setNumber\": 3, \"intervalAfterSeconds\": 150 }\n");
        sb.append("        ]\n");
        sb.append("      }\n");
        sb.append("    ]\n");
        sb.append("  }\n");
        sb.append("}\n\n");

        // 3. Recipe Context Data (Scoped according to ContextScope)
        sb.append("【ユーザーが登録している最新トレーニングレシピデータ】\n");

        if (scope == ContextScope.ALL_RECIPES) {
            sb.append("※ 現在は「全レシピ参照モード」です。保存されているすべてのレシピを参照し、複数レシピの比較や横断的な質問（例: セット数の比較、インターバルの比較、部位ごとの構成の違い）にも正確に回答してください。\n\n");
            if (allRecipes != null && !allRecipes.isEmpty()) {
                int validCount = 0;
                for (int i = 0; i < allRecipes.size(); i++) {
                    TrainingRecipe r = allRecipes.get(i);
                    if (r == null) continue;
                    validCount++;
                    String rName = (r.getName() != null && !r.getName().trim().isEmpty()) ? r.getName() : "レシピ " + validCount;
                    sb.append("--- [レシピ ").append(validCount).append(": ").append(rName).append("] ---\n");
                    sb.append(formatSingleRecipe(r)).append("\n");
                }
                if (validCount == 0) {
                    sb.append("※ 現在、アプリ内に有効なレシピはありません。\n");
                }
            } else {
                sb.append("※ 現在、アプリ内に登録されているレシピはありません。\n");
            }
        } else {
            // CURRENT_RECIPE Scope (Token-optimized)
            sb.append("※ 現在は「現在のレシピ参照モード」です。選択中のレシピに焦点を当てて回答してください。\n\n");
            if (currentRecipe != null) {
                sb.append("■ 現在選択中のレシピ:\n");
                sb.append(formatSingleRecipe(currentRecipe)).append("\n");
            } else {
                sb.append("※ 現在選択されているレシピはありません。\n");
            }
        }

        // 4. Long-term Memory & Compressed History
        if (longTermMemory != null && !longTermMemory.isEmpty()) {
            sb.append("\n").append(longTermMemory.toPromptContextText()).append("\n");
        }

        return sb.toString();
    }

    private static String formatSingleRecipe(TrainingRecipe recipe) {
        if (recipe == null) return "(なし)";
        StringBuilder sb = new StringBuilder();
        String name = (recipe.getName() != null && !recipe.getName().trim().isEmpty()) ? recipe.getName() : "名称未設定";
        sb.append("レシピ名: ").append(name).append("\n");
        if (recipe.getDescription() != null && !recipe.getDescription().trim().isEmpty()) {
            sb.append("説明: ").append(recipe.getDescription()).append("\n");
        }

        List<Exercise> exercises = recipe.getExercises();
        if (exercises == null || exercises.isEmpty()) {
            sb.append("種目: 登録なし\n");
            return sb.toString();
        }

        sb.append("種目数: ").append(exercises.size()).append(" 種目 / 合計 ").append(recipe.getTotalSets()).append(" セット\n");
        int validExIndex = 0;
        for (int i = 0; i < exercises.size(); i++) {
            Exercise ex = exercises.get(i);
            if (ex == null) continue;
            validExIndex++;
            String exName = (ex.getName() != null && !ex.getName().trim().isEmpty()) ? ex.getName() : "種目 " + validExIndex;
            sb.append("  種目 ").append(validExIndex).append(": ").append(exName)
                    .append(" (").append(ex.getSetCount()).append(" セット)\n");

            List<ExerciseSetConfig> setConfigs = ex.getSets();
            if (setConfigs != null && !setConfigs.isEmpty()) {
                for (int s = 0; s < setConfigs.size(); s++) {
                    ExerciseSetConfig sc = setConfigs.get(s);
                    if (sc == null) continue;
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
        if (totalSeconds < 0) totalSeconds = 0;
        int m = totalSeconds / 60;
        int s = totalSeconds % 60;
        return String.format(Locale.getDefault(), "%02d:%02d", m, s);
    }
}
