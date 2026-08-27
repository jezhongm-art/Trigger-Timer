package com.example.trigger_timer.ai;

/**
 * Defines the reference mode for AI recipe context:
 * - CURRENT_RECIPE: Only sends the currently selected active training recipe.
 * - NONE: Sends zero recipe data, allowing general workout Q&A and minimizing input tokens.
 */
public enum ContextScope {
    CURRENT_RECIPE("現在のレシピ"),
    NONE("参照しない");

    private final String displayName;

    ContextScope(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
