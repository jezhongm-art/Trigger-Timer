package com.example.trigger_timer.ai;

/**
 * Immutable accounting of token usage across context categories.
 * Provides clear visibility into how the total context budget is distributed.
 */
public class TokenBudgetBreakdown {
    private final int systemInstructionTokens;
    private final int recipeTokens;
    private final int nutritionTokens;
    private final int memoryTokens;
    private final int historyTokens;
    private final int userMessageTokens;
    private final int turnOverheadTokens;
    private final int totalEstimatedTokens;
    private final int maxBudget;

    public TokenBudgetBreakdown(int systemInstructionTokens,
                                int recipeTokens,
                                int nutritionTokens,
                                int memoryTokens,
                                int historyTokens,
                                int userMessageTokens,
                                int turnOverheadTokens,
                                int totalEstimatedTokens,
                                int maxBudget) {
        this.systemInstructionTokens = systemInstructionTokens;
        this.recipeTokens = recipeTokens;
        this.nutritionTokens = nutritionTokens;
        this.memoryTokens = memoryTokens;
        this.historyTokens = historyTokens;
        this.userMessageTokens = userMessageTokens;
        this.turnOverheadTokens = turnOverheadTokens;
        this.totalEstimatedTokens = totalEstimatedTokens;
        this.maxBudget = maxBudget;
    }

    public int getSystemInstructionTokens() {
        return systemInstructionTokens;
    }

    public int getRecipeTokens() {
        return recipeTokens;
    }

    public int getNutritionTokens() {
        return nutritionTokens;
    }

    public int getMemoryTokens() {
        return memoryTokens;
    }

    public int getHistoryTokens() {
        return historyTokens;
    }

    public int getUserMessageTokens() {
        return userMessageTokens;
    }

    public int getTurnOverheadTokens() {
        return turnOverheadTokens;
    }

    public int getTotalEstimatedTokens() {
        return totalEstimatedTokens;
    }

    public int getMaxBudget() {
        return maxBudget;
    }

    public boolean isWithinBudget() {
        return totalEstimatedTokens <= maxBudget;
    }

    @Override
    public String toString() {
        return "TokenBudgetBreakdown{" +
                "system=" + systemInstructionTokens +
                ", recipe=" + recipeTokens +
                ", nutrition=" + nutritionTokens +
                ", memory=" + memoryTokens +
                ", history=" + historyTokens +
                ", user=" + userMessageTokens +
                ", overhead=" + turnOverheadTokens +
                ", total=" + totalEstimatedTokens +
                "/" + maxBudget +
                ", withinBudget=" + isWithinBudget() +
                '}';
    }
}
