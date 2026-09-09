package com.example.trigger_timer.model;

/**
 * Categorization for meals: Breakfast, Lunch, Dinner, Snack, or Other.
 */
public enum MealType {
    BREAKFAST("朝食"),
    LUNCH("昼食"),
    DINNER("夕食"),
    SNACK("間食"),
    OTHER("その他");

    private final String displayName;

    MealType(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }

    public static MealType fromString(String text) {
        if (text == null || text.trim().isEmpty()) {
            return OTHER;
        }
        String clean = text.trim().toUpperCase();
        for (MealType type : values()) {
            if (type.name().equalsIgnoreCase(clean) || type.displayName.equalsIgnoreCase(text.trim())) {
                return type;
            }
        }
        if (text.contains("朝")) return BREAKFAST;
        if (text.contains("昼")) return LUNCH;
        if (text.contains("夕") || text.contains("晩") || text.contains("夜")) return DINNER;
        if (text.contains("間") || text.contains("おやつ") || text.contains("スナック")) return SNACK;
        return OTHER;
    }
}
