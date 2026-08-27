package com.example.trigger_timer.ai.dto;

import com.google.gson.annotations.SerializedName;

public class ThinkingConfig {
    @SerializedName("thinkingLevel")
    private String thinkingLevel = "low";

    public ThinkingConfig() {}

    public ThinkingConfig(String thinkingLevel) {
        this.thinkingLevel = thinkingLevel;
    }

    public String getThinkingLevel() {
        return thinkingLevel;
    }

    public void setThinkingLevel(String thinkingLevel) {
        this.thinkingLevel = thinkingLevel;
    }
}
