package com.example.trigger_timer.ai.dto;

import com.google.gson.annotations.SerializedName;

/**
 * Thinking configuration for Gemini 3.7 Flash REST API (v1beta).
 * Google Gemini REST API requires 'thinkingBudget' (integer).
 * Setting thinkingBudget = 0 bypasses extended reasoning for instant conversational response.
 */
public class ThinkingConfig {
    @SerializedName("thinkingBudget")
    private Integer thinkingBudget = 0;

    public ThinkingConfig() {
        this.thinkingBudget = 0;
    }

    public ThinkingConfig(Integer thinkingBudget) {
        this.thinkingBudget = thinkingBudget;
    }

    public Integer getThinkingBudget() {
        return thinkingBudget;
    }

    public void setThinkingBudget(Integer thinkingBudget) {
        this.thinkingBudget = thinkingBudget;
    }
}
