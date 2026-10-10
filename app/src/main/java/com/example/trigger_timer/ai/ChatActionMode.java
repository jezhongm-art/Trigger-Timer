package com.example.trigger_timer.ai;

/**
 * Defines the user's explicit action mode for AI chat interaction:
 * - OFF: Normal conversation mode (default). No proactive meal or training candidate generation.
 * - MEAL: Interprets food statements/photos as meal-analysis/registration intent.
 * - TRAINING_MENU: Interprets workout requests as training-menu creation/modification intent.
 */
public enum ChatActionMode {
    OFF("OFF"),
    MEAL("食事"),
    TRAINING_MENU("トレーニングメニュー");

    private final String displayName;

    ChatActionMode(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }

    /**
     * Indicates whether this mode allows proactive meal candidate generation.
     */
    public boolean allowsProactiveMealCandidate() {
        return this == MEAL;
    }

    /**
     * Indicates whether this mode allows proactive recipe/training-menu candidate generation.
     */
    public boolean allowsProactiveRecipeCandidate() {
        return this == TRAINING_MENU;
    }

    /**
     * Resolves ChatActionMode by ordinal index with safe fallback to OFF.
     */
    public static ChatActionMode fromIndex(int index) {
        if (index < 0 || index >= values().length) {
            return OFF;
        }
        return values()[index];
    }
}
