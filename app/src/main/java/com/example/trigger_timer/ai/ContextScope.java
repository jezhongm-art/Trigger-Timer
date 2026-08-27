package com.example.trigger_timer.ai;

/**
 * Defines the reference scope for AI recipe context:
 * - CURRENT_RECIPE: Only sends the currently selected active recipe (token-efficient).
 * - ALL_RECIPES: Sends all registered recipes to allow cross-recipe comparison and global analysis.
 */
public enum ContextScope {
    CURRENT_RECIPE("現在のレシピ"),
    ALL_RECIPES("すべてのレシピ");

    private final String displayName;

    ContextScope(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
