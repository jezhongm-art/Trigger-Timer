package com.example.trigger_timer.ai.dto;

import com.google.gson.annotations.SerializedName;

public class GenerationConfig {
    @SerializedName("temperature")
    private Double temperature;

    @SerializedName("maxOutputTokens")
    private Integer maxOutputTokens;

    @SerializedName("thinkingConfig")
    private ThinkingConfig thinkingConfig;

    public GenerationConfig() {}

    public GenerationConfig(Double temperature, Integer maxOutputTokens, String thinkingLevel) {
        this.temperature = temperature;
        this.maxOutputTokens = maxOutputTokens;
        if (thinkingLevel != null) {
            this.thinkingConfig = new ThinkingConfig(thinkingLevel);
        }
    }

    public Double getTemperature() {
        return temperature;
    }

    public void setTemperature(Double temperature) {
        this.temperature = temperature;
    }

    public Integer getMaxOutputTokens() {
        return maxOutputTokens;
    }

    public void setMaxOutputTokens(Integer maxOutputTokens) {
        this.maxOutputTokens = maxOutputTokens;
    }

    public ThinkingConfig getThinkingConfig() {
        return thinkingConfig;
    }

    public void setThinkingConfig(ThinkingConfig thinkingConfig) {
        this.thinkingConfig = thinkingConfig;
    }
}
