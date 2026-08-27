package com.example.trigger_timer.ai;

import com.example.trigger_timer.model.TrainingRecipe;

/**
 * Represents a single message in the AI chat conversation.
 * Can optionally contain an AI-proposed TrainingRecipe card for user confirmation.
 */
public class ChatMessage {
    public enum Sender {
        USER,
        AI,
        SYSTEM
    }

    private final String id;
    private final Sender sender;
    private final String text;
    private final long timestamp;
    private boolean isError;

    // AI-proposed Recipe for user confirmation
    private TrainingRecipe proposedRecipe;
    private boolean isRecipeAdded = false;
    private boolean isRecipeCancelled = false;

    public ChatMessage(Sender sender, String text) {
        this(sender, text, false);
    }

    public ChatMessage(Sender sender, String text, boolean isError) {
        this.id = String.valueOf(System.currentTimeMillis()) + "_" + Math.random();
        this.sender = sender;
        this.text = text;
        this.timestamp = System.currentTimeMillis();
        this.isError = isError;
    }

    public ChatMessage(Sender sender, String text, TrainingRecipe proposedRecipe) {
        this(sender, text, false);
        this.proposedRecipe = proposedRecipe;
    }

    public String getId() {
        return id;
    }

    public Sender getSender() {
        return sender;
    }

    public String getText() {
        return text;
    }

    public long getTimestamp() {
        return timestamp;
    }

    public boolean isError() {
        return isError;
    }

    public void setError(boolean error) {
        isError = error;
    }

    public TrainingRecipe getProposedRecipe() {
        return proposedRecipe;
    }

    public void setProposedRecipe(TrainingRecipe proposedRecipe) {
        this.proposedRecipe = proposedRecipe;
    }

    public boolean hasProposedRecipe() {
        return proposedRecipe != null;
    }

    public boolean isRecipeAdded() {
        return isRecipeAdded;
    }

    public void setRecipeAdded(boolean recipeAdded) {
        isRecipeAdded = recipeAdded;
    }

    public boolean isRecipeCancelled() {
        return isRecipeCancelled;
    }

    public void setRecipeCancelled(boolean recipeCancelled) {
        isRecipeCancelled = recipeCancelled;
    }
}
