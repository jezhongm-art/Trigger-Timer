package com.example.trigger_timer.ai;

import com.example.trigger_timer.model.Exercise;
import com.example.trigger_timer.model.ExerciseSetConfig;
import com.example.trigger_timer.model.TrainingRecipe;

import java.util.List;

/**
 * Validates AI-generated TrainingRecipe structures against domain rules.
 */
public class RecipeGenerationValidator {

    public static class ValidationResult {
        private final boolean valid;
        private final String errorMessage;

        public ValidationResult(boolean valid, String errorMessage) {
            this.valid = valid;
            this.errorMessage = errorMessage;
        }

        public boolean isValid() {
            return valid;
        }

        public String getErrorMessage() {
            return errorMessage;
        }
    }

    /**
     * Strictly validates the structure of an AI-proposed TrainingRecipe.
     */
    public static ValidationResult validate(TrainingRecipe recipe) {
        if (recipe == null) {
            return new ValidationResult(false, "レシピデータが空です。");
        }

        if (recipe.getName() == null || recipe.getName().trim().isEmpty()) {
            return new ValidationResult(false, "レシピ名が設定されていません。");
        }

        List<Exercise> exercises = recipe.getExercises();
        if (exercises == null || exercises.isEmpty()) {
            return new ValidationResult(false, "種目が1つも登録されていません。");
        }

        if (exercises.size() > 20) {
            return new ValidationResult(false, "種目数が多すぎます（最大20種目）。");
        }

        for (int i = 0; i < exercises.size(); i++) {
            Exercise ex = exercises.get(i);
            if (ex == null) {
                return new ValidationResult(false, "種目データ " + (i + 1) + " が無効です。");
            }

            if (ex.getName() == null || ex.getName().trim().isEmpty()) {
                return new ValidationResult(false, "種目 " + (i + 1) + " の名前が空です。");
            }

            List<ExerciseSetConfig> sets = ex.getSets();
            if (sets == null || sets.isEmpty()) {
                return new ValidationResult(false, ex.getName() + " のセット数が0です。");
            }

            if (sets.size() > 30) {
                return new ValidationResult(false, ex.getName() + " のセット数が多すぎます（最大30セット）。");
            }

            for (int s = 0; s < sets.size(); s++) {
                ExerciseSetConfig setConfig = sets.get(s);
                if (setConfig == null) {
                    return new ValidationResult(false, ex.getName() + " のSET " + (s + 1) + " が無効です。");
                }

                int interval = setConfig.getIntervalAfterSeconds();
                if (interval < 0 || interval > 3600) {
                    return new ValidationResult(false, ex.getName() + " のSET " + (s + 1) + " のインターバル（" + interval + "秒）が範囲外です（0〜3600秒）。");
                }
            }
        }

        return new ValidationResult(true, null);
    }
}
