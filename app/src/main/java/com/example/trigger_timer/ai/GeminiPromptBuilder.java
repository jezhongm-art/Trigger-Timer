package com.example.trigger_timer.ai;

import com.example.trigger_timer.ai.model.ConversationMemory;
import com.example.trigger_timer.model.Exercise;
import com.example.trigger_timer.model.ExerciseSetConfig;
import com.example.trigger_timer.model.MealRecord;
import com.example.trigger_timer.model.TrainingRecipe;

import java.util.List;
import java.util.Locale;

/**
 * Builds structured hierarchical prompt context for Gemini AI (gemini-3.5-flash-lite / gemini-4-hydrogen):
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
     * Determines whether the user message states eating/drinking food to log into the meal calendar.
     */
    public static boolean isMealLogRequest(String message) {
        if (message == null || message.trim().isEmpty()) return false;
        String text = message.trim();
        String lower = text.toLowerCase(Locale.ROOT);

        // 1. Exclude explicit recipe creation or general fitness training
        if (isRecipeCreationRequest(text)) return false;

        // 2. Check future/wish/intention expressions that are NOT actual consumption
        if (lower.contains("食べたい") || lower.contains("飲みたい")
                || lower.contains("食べよう") || lower.contains("飲もう")
                || lower.contains("食べる予定") || lower.contains("飲む予定")
                || lower.contains("食べるつもり") || lower.contains("飲むつもり")
                || lower.contains("食べられますか") || lower.contains("食べてもいい")) {
            return false;
        }

        // 3. Check purchase/shopping only (without eating)
        if ((lower.contains("買っ") || lower.contains("買い") || lower.contains("購入"))
                && !lower.contains("食べ") && !lower.contains("飲") && !lower.contains("摂取")) {
            return false;
        }

        // 4. Questions about nutrition/calories without eating verbs
        boolean isQuestion = lower.contains("?") || lower.contains("？")
                || lower.contains("教えて") || lower.contains("どう思う")
                || lower.contains("何カロリー") || lower.contains("どれくらい")
                || lower.contains("って何") || lower.contains("とは");
        boolean hasEatingVerb = lower.contains("食べた") || lower.contains("たべた")
                || lower.contains("食べまし") || lower.contains("たべまし")
                || lower.contains("食った") || lower.contains("くった")
                || lower.contains("飲んだ") || lower.contains("のんだ")
                || lower.contains("飲みまし") || lower.contains("のみまし")
                || lower.contains("いただきました") || lower.contains("いただいた")
                || lower.contains("摂取した") || lower.contains("摂取しました")
                || lower.contains("平らげた") || lower.contains("完食した");

        if (isQuestion && !hasEatingVerb) {
            return false;
        }

        // 5. Positive eating patterns:
        if (hasEatingVerb) {
            return true;
        }

        // Meal prefix patterns: "朝食に...", "昼食に...", "昼ごはんに...", "夕食に...", "晩御飯に...", "間食に...", "おやつに...", "夜食に..."
        boolean hasMealPrefix = lower.contains("朝食に") || lower.contains("朝ごはんに") || lower.contains("朝飯に") || lower.contains("朝に")
                || lower.contains("昼食に") || lower.contains("昼ごはんに") || lower.contains("昼飯に") || lower.contains("昼に")
                || lower.contains("夕食に") || lower.contains("夕飯に") || lower.contains("夜ごはんに") || lower.contains("晩御飯に") || lower.contains("夜に")
                || lower.contains("間食に") || lower.contains("おやつに") || lower.contains("夜食に");

        if (hasMealPrefix && !isQuestion) {
            return true;
        }

        return false;
    }

    /**
     * Determines whether the user message confirms/accepts an AI-proposed candidate (meal or recipe).
     */
    public static boolean isConfirmationRequest(String message) {
        if (message == null || message.trim().isEmpty()) return false;
        String lower = message.trim().toLowerCase(Locale.ROOT);
        lower = lower.replaceAll("[!！。、.,\\s]", "");

        return lower.equals("追加して") || lower.equals("追加してください") || lower.equals("追加")
                || lower.equals("これで追加") || lower.equals("これで追加して") || lower.equals("これで追加してください")
                || lower.equals("登録して") || lower.equals("登録してください") || lower.equals("登録")
                || lower.equals("これで登録") || lower.equals("これで登録して") || lower.equals("これで登録してください")
                || lower.equals("保存して") || lower.equals("保存してください") || lower.equals("保存")
                || lower.equals("これで保存") || lower.equals("これで保存して")
                || lower.equals("記録して") || lower.equals("記録してください") || lower.equals("記録")
                || lower.equals("これでok") || lower.equals("これでいい") || lower.equals("これでお願いします") || lower.equals("これでお願い")
                || lower.equals("ok") || lower.equals("おねがい") || lower.equals("お願い") || lower.equals("お願いします")
                || lower.equals("はい") || lower.equals("はいおねがいします") || lower.equals("はいお願いします")
                || lower.equals("カレンダーに追加") || lower.equals("カレンダーに追加して") || lower.equals("カレンダーに保存") || lower.equals("カレンダーに保存して")
                || lower.equals("カレンダーへ追加") || lower.equals("カレンダーへ追加して") || lower.equals("カレンダーへ保存") || lower.equals("カレンダーへ保存して");
    }

    /**
     * Backward-compatible alias for isConfirmationRequest.
     */
    public static boolean isMealConfirmationRequest(String message) {
        return isConfirmationRequest(message);
    }

    /**
     * Determines whether the user explicitly requests discarding/purging the pending candidate.
     */
    public static boolean isExplicitDiscardRequest(String message) {
        if (message == null || message.trim().isEmpty()) return false;
        String lower = message.trim().toLowerCase(Locale.ROOT);
        lower = lower.replaceAll("[!！。、.,\\s]", "");

        return lower.contains("破棄") || lower.contains("もう記録しない") || lower.contains("記録しない")
                || lower.contains("いらない") || lower.contains("要らない")
                || lower.contains("忘れて") || lower.contains("候補を削除") || lower.contains("候補削除")
                || lower.contains("取り消し") || lower.equals("キャンセルして破棄")
                || lower.equals("やめる") || lower.equals("やめて") || lower.equals("やめとく")
                || lower.equals("登録しない") || lower.equals("追加しない");
    }

    /**
     * Determines whether the user message requests modification of a pending training recipe candidate.
     */
    public static boolean isRecipeModificationRequest(String message) {
        if (message == null || message.trim().isEmpty()) return false;
        String lower = message.trim().toLowerCase(Locale.ROOT);

        // Sets modification: e.g. "3セットにして", "4セットに変更", "5セットにしてください", "セット数を増やして"
        boolean hasSetKeyword = lower.matches(".*\\d+\\s*セット.*")
                || lower.contains("セット数") || lower.contains("セットに変更") || lower.contains("セットにして")
                || lower.contains("セット増や") || lower.contains("セット減ら") || lower.contains("セットではなく");

        // Exercise addition/removal/substitution: e.g. "外して", "外してください", "削って", "除外", "抜いて", "追加して", "入れて", "変えて", "変更して", "代わりに"
        boolean hasExerciseAdjustmentVerb = lower.contains("外して") || lower.contains("はずして")
                || lower.contains("削って") || lower.contains("除外") || lower.contains("抜いて")
                || lower.contains("追加して") || lower.contains("入れて") || lower.contains("差し替えて")
                || lower.contains("変えて") || lower.contains("代わりに") || lower.contains("やめて");

        // Workout exercises or terminology:
        boolean hasWorkoutTerm = lower.contains("ベンチプレス") || lower.contains("スクワット")
                || lower.contains("デッドリフト") || lower.contains("ダンベル") || lower.contains("バーベル")
                || lower.contains("懸垂") || lower.contains("腕立て") || lower.contains("腹筋")
                || lower.contains("フライ") || lower.contains("プレス") || lower.contains("ロウ")
                || lower.contains("カール") || lower.contains("種目");

        // Interval / Rest modification:
        boolean hasIntervalKeyword = (lower.contains("インターバル") || lower.contains("休憩") || lower.contains("秒") || lower.contains("分"))
                && (lower.contains("にして") || lower.contains("変更") || lower.contains("短く") || lower.contains("長く") || lower.contains("増や") || lower.contains("減ら"));

        // Level / Style adjustment:
        boolean hasStyleKeyword = (lower.contains("初心者") || lower.contains("上級者") || lower.contains("自重") || lower.contains("自宅") || lower.contains("キツく") || lower.contains("ハード") || lower.contains("簡単"))
                && (lower.contains("にして") || lower.contains("向けにして") || lower.contains("変更") || lower.contains("作って") || lower.contains("直して"));

        if (hasSetKeyword) return true;
        if (hasIntervalKeyword) return true;
        if (hasStyleKeyword) return true;
        if (hasWorkoutTerm && (hasExerciseAdjustmentVerb || lower.contains("変更") || lower.contains("修正") || lower.contains("にして"))) return true;
        if (hasExerciseAdjustmentVerb && (lower.contains("種目") || lower.contains("メニュー") || lower.contains("レシピ"))) return true;

        return false;
    }

    /**
     * Determines whether the user message requests modification of the pending meal candidate.
     */
    public static boolean isMealModificationRequest(String message) {
        if (message == null || message.trim().isEmpty()) return false;
        String lower = message.trim().toLowerCase(Locale.ROOT);

        // Portion changes
        boolean hasPortionKeyword = lower.contains("半分") || lower.contains("半量") || lower.contains("1/2")
                || lower.contains("3分の1") || lower.contains("1/3") || lower.contains("2倍")
                || lower.contains("残した") || lower.contains("少なめ") || lower.contains("多め")
                || lower.matches(".*\\d+\\s*(g|グラム|個|袋|本|杯).*");

        // Meal type changes
        boolean hasMealTypeChange = (lower.contains("朝食") || lower.contains("朝ごはん") || lower.contains("朝飯")
                || lower.contains("昼食") || lower.contains("昼ごはん") || lower.contains("昼飯")
                || lower.contains("夕食") || lower.contains("夕飯") || lower.contains("夜ごはん") || lower.contains("晩御飯")
                || lower.contains("間食") || lower.contains("おやつ") || lower.contains("夜食"))
                && (lower.contains("にして") || lower.contains("に変更") || lower.contains("に変えて")
                || lower.contains("ではなく") || lower.contains("じゃなくて"));

        // Food addition/removal/substitution
        boolean hasFoodAdjustment = lower.contains("も食べた") || lower.contains("も飲んだ")
                || lower.contains("じゃなくて") || lower.contains("ではなくて")
                || lower.contains("抜いて") || lower.contains("なしで") || lower.contains("ナシで")
                || ((lower.contains("追加") || lower.contains("外して")) && !lower.contains("セット") && !lower.contains("種目"));

        // Nutrient recalculation
        boolean hasNutrientRecalc = (lower.contains("カロリー") || lower.contains("pfc") || lower.contains("タンパク質")
                || lower.contains("脂質") || lower.contains("炭水化物") || lower.contains("糖質"))
                && (lower.contains("再計算") || lower.contains("計算") || lower.contains("増やして") || lower.contains("減らして") || lower.contains("抑えて"));

        // Generic modification verbs
        boolean hasAdjustmentVerb = lower.contains("変更して") || lower.contains("に変更") || lower.contains("変えて")
                || lower.contains("間違えた") || lower.contains("修正して") || lower.contains("直して");

        return hasPortionKeyword || hasMealTypeChange || hasFoodAdjustment || hasNutrientRecalc
                || hasAdjustmentVerb;
    }

    /**
     * Determines whether the user message is a general modification request that can apply to any candidate.
     */
    public static boolean isGenericModificationRequest(String message) {
        if (message == null || message.trim().isEmpty()) return false;
        String lower = message.trim().toLowerCase(Locale.ROOT);

        return lower.contains("修正して") || lower.contains("修正してください") || lower.contains("修正お願い")
                || lower.contains("直して") || lower.contains("直してください")
                || lower.contains("変更して") || lower.contains("変更してください") || lower.contains("変更お願い")
                || lower.contains("作り直して") || lower.contains("作り直してください")
                || lower.contains("やり直して") || lower.contains("やり直してください")
                || lower.contains("内容を修正") || lower.contains("この内容を変更")
                || lower.contains("候補を修正") || lower.contains("さっきの候補を") || lower.contains("先ほどの候補を");
    }

    /**
     * Evaluates if message is a modification instruction for a specific pending candidate.
     */
    public static boolean isPendingCandidateModificationRequest(String message, PendingCandidate candidate) {
        if (message == null || message.trim().isEmpty() || candidate == null || !candidate.isModifiable()) {
            return false;
        }
        if (isExplicitDiscardRequest(message) || isConfirmationRequest(message)) {
            return false;
        }

        if (candidate.getType() == PendingCandidate.Type.RECIPE) {
            return isRecipeModificationRequest(message) || isGenericModificationRequest(message);
        } else if (candidate.getType() == PendingCandidate.Type.MEAL) {
            return isMealModificationRequest(message) || isGenericModificationRequest(message);
        }
        return false;
    }

    /**
     * Detects modification requests when NO candidate exists, avoiding hallucinating a candidate.
     */
    public static boolean isAmbiguousModificationWithoutCandidate(String message) {
        if (message == null || message.trim().isEmpty()) return false;
        if (isExplicitDiscardRequest(message) || isConfirmationRequest(message) || isRecipeCreationRequest(message) || isMealLogRequest(message)) {
            return false;
        }
        return isRecipeModificationRequest(message) || isMealModificationRequest(message) || isGenericModificationRequest(message);
    }

    /**
     * Builds instruction prompt for natural language meal analysis and candidate generation.
     */
    public static String buildNaturalLanguageMealPrompt(String userText,
                                                        MealRecord previousCandidate,
                                                        String deviceDateString,
                                                        String deviceTimeString) {
        StringBuilder sb = new StringBuilder();
        sb.append("あなたはトレーニング・栄養管理アプリ「Trigger Timer」の食事解析AIです。\n");
        sb.append("ユーザーの発言から食事内容、食事区分、日付、食品/商品を調査・推定し、食事記録候補を生成して指定のStructured Output JSON形式で出力してください。\n\n");
        sb.append(getActionModeInstruction(ChatActionMode.MEAL));

        sb.append("【端末の基準日時】\n");
        sb.append("- 本日の日付: ").append(deviceDateString).append("\n");
        sb.append("- 現在時刻: ").append(deviceTimeString).append("\n\n");

        sb.append("【解析および推定ルール】\n");
        sb.append("1. 【商品・食品の特定】\n");
        sb.append("   - 市販品・メーカー商品（例: 「ポテロング」「セブンイレブンのサラダチキン」等）の場合:\n");
        sb.append("     メーカー名、正式商品名、標準内容量、公表栄養成分（カロリー、タンパク質、脂質、炭水化物、食物繊維、糖質、塩分相当量）を知識ベースから調査・特定し、可能な限り正確な数値を反映してください。\n");
        sb.append("     この場合の sourceType は \"OFFICIAL_PRODUCT_INFO\" としてください。\n");
        sb.append("   - 一般的な料理・手料理（例: 「カレーライス」「鮭の塩焼き」等）の場合:\n");
        sb.append("     標準的な1人前レシピに基づく推定値とし、sourceType は \"AI_ESTIMATE\" としてください。\n");
        sb.append("   - ユーザーがグラム数や数値を明示している場合はそれを最優先し、sourceType は \"USER_PROVIDED\" としてください。\n");
        sb.append("2. 【摂取量の推定】\n");
        sb.append("   - ユーザーが「1袋」「1本」「半分」などの分量を明示していない場合、市販品は一般的な1包装（1袋/1本/1個）、料理は1人前を食べたと仮定して推定し、portion に「1袋 (約43g)」のように明記してください。\n");
        sb.append("3. 【食事区分の推定】\n");
        sb.append("   - 発言に明示がある場合（「間食に」「朝食に」「昼に」等）はそれを最優先（BREAKFAST, LUNCH, DINNER, SNACK, OTHER）。\n");
        sb.append("   - 明示がない場合は発話時刻から推定してください（5:00-10:59: BREAKFAST, 11:00-14:59: LUNCH, 17:00-21:59: DINNER, それ以外: SNACK）。\n");
        sb.append("4. 【日付の解決】\n");
        sb.append("   - 「昨日」と発言していれば昨日の日付（YYYY-MM-DD）、「一昨日」なら一昨日の日付を設定してください。\n");
        sb.append("   - 日付の指定がなければ本日の日付（").append(deviceDateString).append("）を設定してください。\n");
        sb.append("5. 【捏造の厳禁（反ハルシネーション）】\n");
        sb.append("   - 「お菓子食べた」「ご飯食べた」「何か飲んだ」のように、具体的な食品や商品が特定できない曖昧な発言の場合は、勝手に架空の特定商品（例: ポテトチップスうすしお味等）を捏造してはいけません。\n");
        sb.append("   - この場合は候補レコードを生成せず、action を \"chat\" とし、具体的な商品名や食べた分量をユーザーに質問する丁寧なメッセージを出力してください。\n");
        sb.append("6. 【絵文字の禁止】\n");
        sb.append("   - 絵文字は一切使用しないでください。\n");
        sb.append("7. 【出力フォーマット】\n");
        sb.append("   - 必ず以下のJSON形式のみを出力してください（Markdownコードブロックなし、プレーンなJSON形式）。\n\n");

        sb.append("■ 食事候補生成時のJSON形式:\n");
        sb.append("{\n");
        sb.append("  \"action\": \"analyze_meal\",\n");
        sb.append("  \"message\": \"推定した商品や分量の概要、栄養面の一言コメント（絵文字なし）\",\n");
        sb.append("  \"meal\": {\n");
        sb.append("    \"name\": \"食品名・商品名（例: ポテロング）\",\n");
        sb.append("    \"dateString\": \"YYYY-MM-DD\",\n");
        sb.append("    \"mealType\": \"SNACK\",\n");
        sb.append("    \"calories\": 213.0,\n");
        sb.append("    \"protein\": 2.5,\n");
        sb.append("    \"fat\": 7.9,\n");
        sb.append("    \"carbohydrates\": 33.0,\n");
        sb.append("    \"fiber\": 1.2,\n");
        sb.append("    \"sugar\": 31.8,\n");
        sb.append("    \"salt\": 0.6,\n");
        sb.append("    \"sourceType\": \"OFFICIAL_PRODUCT_INFO\",\n");
        sb.append("    \"estimationNote\": \"森永製菓 ポテロング（1袋43g想定）の公表・標準栄養成分に基づく推定値です。\",\n");
        sb.append("    \"foodItems\": [\n");
        sb.append("      { \"name\": \"ポテロング (森永製菓)\", \"portion\": \"1袋 (43g)\", \"calories\": 213.0, \"protein\": 2.5, \"fat\": 7.9, \"carbohydrates\": 33.0 }\n");
        sb.append("    ]\n");
        sb.append("  }\n");
        sb.append("}\n\n");

        sb.append("■ 食品名が不明で質問する場合のJSON形式:\n");
        sb.append("{\n");
        sb.append("  \"action\": \"chat\",\n");
        sb.append("  \"message\": \"何のお菓子をどれくらいの量召し上がりましたか？具体的な商品名や個数を教えていただければ、栄養素を計算して食事記録の候補を作成します。\"\n");
        sb.append("}\n\n");

        if (previousCandidate != null) {
            sb.append("【直前に提示した食事記録候補のデータ（修正ベース）】\n");
            try {
                sb.append(previousCandidate.toJsonObject().toString()).append("\n");
                sb.append("ユーザーが分量の変更（半分にした、200g等）、食事区分の変更（昼食から夕食へ等）、食材の追加や除外、カロリー再計算などを指示している場合は、上記データをベースに各数値を正確に再計算して新しい食事候補JSONを出力してください。\n");
                sb.append("ユーザーの指示に含まれるすべての修正要望を1回の出力で反映してください。\n");
                sb.append("messageフィールドには「修正した食事記録候補を作成しました。」など、修正内容の概要を簡潔に記載してください（絵文字なし）。\n\n");
            } catch (Exception ignored) {}
        }

        sb.append("【ユーザーの発言】\n").append(userText.trim()).append("\n");
        return sb.toString();
    }

    /**
     * Builds instruction prompt for food photo nutritional analysis using Structured Output JSON.
     */
    public static String buildFoodPhotoAnalysisPrompt(String userNote) {
        StringBuilder sb = new StringBuilder();
        sb.append("添付された食事の写真を解析し、料理名、食事区分（朝食/昼食/夕食/間食/その他）、および主要な栄養素（カロリー、PFC、可能なら食物繊維・糖質・塩分）を推定してください。\n\n");
        sb.append(getActionModeInstruction(ChatActionMode.MEAL));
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
     * Builds the explicit Chat Action Mode structured instruction for Gemini.
     */
    public static String getActionModeInstruction(ChatActionMode mode) {
        if (mode == null) mode = ChatActionMode.OFF;
        StringBuilder sb = new StringBuilder();
        sb.append("【CHAT_ACTION_MODE: ").append(mode.name()).append("】\n");
        switch (mode) {
            case MEAL:
                sb.append("・食事・栄養モードです。食事や食品に関する入力・質問は食事解析および食事記録の意図として扱ってください。\n");
                sb.append("・食事登録候補（Meal Candidate）の生成が許可されています。\n");
                sb.append("・通常の食事入力からトレーニングメニュー候補を生成してはいけません（デフォルト動作ではありません）。\n\n");
                break;
            case TRAINING_MENU:
                sb.append("・トレーニングメニューモードです。トレーニングプログラムや筋トレに関する入力をトレーニングメニュー作成・修正の意図として扱ってください。\n");
                sb.append("・トレーニングメニュー候補（Training Candidate）の生成が許可されています。\n");
                sb.append("・通常のトレーニング入力から食事登録候補を生成してはいけません（デフォルト動作ではありません）。\n\n");
                break;
            case OFF:
            default:
                sb.append("・通常会話モード（デフォルト）です。ユーザーの入力を通常の日常会話・相談として扱ってください。\n");
                sb.append("・自発的な食事登録候補の生成を行わないでください（食事候補JSONを作成しないこと）。\n");
                sb.append("・自発的なトレーニングメニュー候補の生成を行わないでください（メニュー候補JSONを作成しないこと）。\n");
                sb.append("・ユーザーが食品や食事内容を発言したという理由だけで「食事として記録しますか？」等と尋ねないでください。\n");
                sb.append("・ユーザーが運動や筋トレを発言したという理由だけで「トレーニングメニューとして登録しますか？」等と尋ねないでください。\n");
                sb.append("・食品や運動への言及のみを理由として登録候補を作成してはいけません。\n");
                sb.append("・ユーザーの入力に対して自然な日本語テキストで丁寧に回答してください（コード形式・JSON形式は不可）。\n\n");
                break;
        }
        return sb.toString();
    }

    /**
     * Builds generic photo instruction respecting Chat Action Mode.
     */
    public static String buildGenericPhotoPrompt(ChatActionMode mode, String userPrompt) {
        StringBuilder sb = new StringBuilder();
        sb.append("添付された画像を解析し、ユーザーの入力や質問に自然な日本語テキストで丁寧に回答してください。\n");
        sb.append("絵文字は一切使用しないでください。\n\n");
        sb.append(getActionModeInstruction(mode != null ? mode : ChatActionMode.OFF));
        if (userPrompt != null && !userPrompt.trim().isEmpty()) {
            sb.append("【ユーザーからのメッセージ】\n").append(userPrompt.trim()).append("\n");
        }
        return sb.toString();
    }

    /**
     * Builds the system instruction for normal text chat (backward-compatible overload).
     */
    public static String buildSystemInstruction(ContextScope scope,
                                                TrainingRecipe targetRecipe,
                                                ConversationMemory longTermMemory) {
        return buildSystemInstruction(ChatActionMode.OFF, scope, targetRecipe, longTermMemory, NutritionScope.NONE, null);
    }

    /**
     * Builds the system instruction for normal text chat with dual recipe and nutrition context support.
     */
    public static String buildSystemInstruction(ContextScope scope,
                                                TrainingRecipe targetRecipe,
                                                ConversationMemory longTermMemory,
                                                NutritionScope nutritionScope,
                                                String nutritionContextText) {
        return buildSystemInstruction(ChatActionMode.OFF, scope, targetRecipe, longTermMemory, nutritionScope, nutritionContextText);
    }

    /**
     * Builds the system instruction for normal text chat with explicit Chat Action Mode support.
     */
    public static String buildSystemInstruction(ChatActionMode actionMode,
                                                ContextScope scope,
                                                TrainingRecipe targetRecipe,
                                                ConversationMemory longTermMemory,
                                                NutritionScope nutritionScope,
                                                String nutritionContextText) {
        StringBuilder sb = new StringBuilder();

        // 1. Core Role & System Instructions
        sb.append("あなたはトレーニングタイマーアプリ「Trigger Timer」のパーソナルトレーニング・栄養アドバイザーAIです。\n");
        if (scope == ContextScope.NONE && (nutritionScope == NutritionScope.NONE || nutritionContextText == null || nutritionContextText.isEmpty())) {
            sb.append("トレーニング理論、筋トレのフォーム、ウォーミングアップ、栄養、休養などについて専門的かつ分かりやすく回答を行ってください。\n\n");
        } else {
            sb.append("ユーザーが参照しているトレーニングレシピや食事記録の内容を正確に理解して回答を行ってください。\n\n");
        }

        // Chat Action Mode structured instruction
        sb.append(getActionModeInstruction(actionMode != null ? actionMode : ChatActionMode.OFF));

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

        sb.append("あなたはトレーニングタイマーアプリ「Trigger Timer」のパーソナルトレーニングAIです。\n");
        sb.append("ユーザーの要望に合わせた最適なトレーニングレシピを設計し、指定のStructured Output JSON形式で出力してください。\n\n");
        sb.append(getActionModeInstruction(ChatActionMode.TRAINING_MENU));
        appendRecipeRulesAndSchema(sb);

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
     * Builds the photo-based training recipe generation prompt (ChatActionMode.TRAINING_MENU).
     * Uses the exact same rules and JSON schema example as buildRecipeGenerationInstruction.
     */
    public static String buildTrainingPhotoAnalysisPrompt(String userNote,
                                                          ContextScope scope,
                                                          TrainingRecipe targetRecipe,
                                                          ConversationMemory longTermMemory) {
        StringBuilder sb = new StringBuilder();
        sb.append("添付された画像（トレーニングメモ、メニュー表、器具の写真など）を読み取り・参考にして、アプリに登録できるトレーニングレシピを設計し、指定のStructured Output JSON形式で出力してください。\n\n");
        sb.append(getActionModeInstruction(ChatActionMode.TRAINING_MENU));
        appendRecipeRulesAndSchema(sb);

        if (scope != ContextScope.NONE && targetRecipe != null) {
            sb.append("【ベースとなる参照中のトレーニングレシピデータ】\n");
            sb.append(formatCompactRecipe(targetRecipe)).append("\n");
        }

        if (longTermMemory != null && !longTermMemory.isEmpty()) {
            sb.append(longTermMemory.toPromptContextText()).append("\n");
        }

        if (userNote != null && !userNote.trim().isEmpty()) {
            sb.append("【ユーザーからの補足・要望】\n").append(userNote.trim()).append("\n");
        }
        return sb.toString();
    }

    /**
     * Appends recipe creation rules and the JSON schema example shared by text and photo recipe generation.
     */
    private static void appendRecipeRulesAndSchema(StringBuilder sb) {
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
    }

    /**
     * Builds the system instruction for modifying an existing training recipe proposal.
     */
    public static String buildRecipeRevisionInstruction(TrainingRecipe previousCandidate,
                                                        String userRevisionText,
                                                        ConversationMemory longTermMemory) {
        StringBuilder sb = new StringBuilder();

        sb.append("あなたはトレーニングタイマーアプリ「Trigger Timer」のパーソナルトレーニングAIです。\n");
        sb.append("ユーザーが直前に提示されたトレーニングレシピ候補の修正を求めています。\n");
        sb.append("ユーザーの修正指示に従い、指定のStructured Output JSON形式で修正後のトレーニングレシピを出力してください。\n\n");
        sb.append(getActionModeInstruction(ChatActionMode.TRAINING_MENU));

        sb.append("【作成ルール】\n");
        sb.append("1. アプリには「回数 (reps)」や「重量 (kg)」の概念はありません。「種目名」「セット数」「セット後の休憩インターバル秒数」のみを設定してください。\n");
        sb.append("2. ユーザーの修正指示（セット数の変更、種目の追加・削除、インターバルの調整など）をすべて漏れなく1回の出力で反映してください。\n");
        sb.append("3. ユーザーが指示していない他の種目や設定内容は、直前の候補データを最大限維持・継承してください。\n");
        sb.append("4. 絵文字は一切使用しないでください。\n");
        sb.append("5. messageフィールドには、「先ほどのレシピ候補を修正しました。」や「ベンチプレスを5セットに変更し、ダンベルフライを除外しました。」のように、修正内容の概要を簡潔かつ自然な日本語で記載してください（絵文字なし）。\n");
        sb.append("6. 出力は必ず以下のJSON形式のみを出力してください（Markdownコードブロックなし、プレーンなJSON形式）。\n\n");

        sb.append("{\n");
        sb.append("  \"action\": \"create_recipe\",\n");
        sb.append("  \"message\": \"修正したレシピ候補の概要や変更点の解説文（絵文字なし）\",\n");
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

        if (previousCandidate != null) {
            sb.append("【直前のレシピ候補データ（修正ベース）】\n");
            sb.append(formatCompactRecipe(previousCandidate)).append("\n\n");
        }

        if (userRevisionText != null && !userRevisionText.trim().isEmpty()) {
            sb.append("【ユーザーからの修正指示】\n").append(userRevisionText.trim()).append("\n\n");
        }

        if (longTermMemory != null && !longTermMemory.isEmpty()) {
            sb.append(longTermMemory.toPromptContextText()).append("\n");
        }

        return sb.toString();
    }

    /**
     * Formats a single recipe into a high-density, token-efficient, compact text representation.
     */
    public static String formatCompactRecipe(TrainingRecipe recipe) {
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
