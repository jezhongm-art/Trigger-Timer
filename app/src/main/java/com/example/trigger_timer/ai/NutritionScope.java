package com.example.trigger_timer.ai;

/**
 * Defines the reference mode for AI nutrition and meal record context:
 * - NONE: Sends zero meal/nutrition data. General training/workout Q&A with minimal tokens.
 * - TODAY: Sends the compressed meal records for today's local date only.
 * - SPECIFIC_DATE: Sends the compressed meal records for a single user-chosen date only.
 */
public enum NutritionScope {
    NONE("参照しない"),
    TODAY("今日の食事記録"),
    SPECIFIC_DATE("指定した日の食事記録");

    private final String displayName;

    NutritionScope(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
