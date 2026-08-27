package com.example.trigger_timer.ai;

/**
 * Defines the reference mode for AI recipe context:
 * - CURRENT_RECIPE: Only sends the currently active training recipe.
 * - NONE: Sends zero recipe data, allowing general workout Q&A with minimal input tokens.
 * - SELECTED_RECIPE: Sends a specific single recipe explicitly chosen by the user from all recipes.
 */
public enum ContextScope {
    CURRENT_RECIPE("現在のレシピ"),
    NONE("参照しない"),
    SELECTED_RECIPE("選択したレシピ");

    private final String displayName;

    ContextScope(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
