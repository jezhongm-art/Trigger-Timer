package com.example.trigger_timer.model;

public enum StepType {
    SET("セット"),
    REST("インターバル"),
    WARMUP("ウォームアップ"),
    COOLDOWN("クールダウン");

    private final String displayName;

    StepType(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
