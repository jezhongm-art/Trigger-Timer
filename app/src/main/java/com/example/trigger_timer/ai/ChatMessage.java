package com.example.trigger_timer.ai;

import android.util.Log;

import com.example.trigger_timer.model.TrainingRecipe;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Represents a single message in the AI chat conversation.
 * Can optionally contain an AI-proposed TrainingRecipe card for user confirmation,
 * or a retryable error state for failed API transmissions.
 * Fully serializable to/from JSON for reliable persistence.
 */
public class ChatMessage {
    private static final String TAG = "ChatMessage";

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

    // Retry support for network failure
    private boolean isRetryable = false;
    private String retryUserText;

    public ChatMessage(Sender sender, String text) {
        this(sender, text, false);
    }

    public ChatMessage(Sender sender, String text, boolean isError) {
        this.id = String.valueOf(System.currentTimeMillis()) + "_" + Math.random();
        this.sender = sender;
        this.text = text != null ? text : "";
        this.timestamp = System.currentTimeMillis();
        this.isError = isError;
    }

    public ChatMessage(Sender sender, String text, TrainingRecipe proposedRecipe) {
        this(sender, text, false);
        this.proposedRecipe = proposedRecipe;
    }

    public ChatMessage(String id, Sender sender, String text, long timestamp, boolean isError,
                       TrainingRecipe proposedRecipe, boolean isRecipeAdded, boolean isRecipeCancelled,
                       boolean isRetryable, String retryUserText) {
        this.id = id;
        this.sender = sender;
        this.text = text != null ? text : "";
        this.timestamp = timestamp;
        this.isError = isError;
        this.proposedRecipe = proposedRecipe;
        this.isRecipeAdded = isRecipeAdded;
        this.isRecipeCancelled = isRecipeCancelled;
        this.isRetryable = isRetryable;
        this.retryUserText = retryUserText;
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

    public boolean isRetryable() {
        return isRetryable;
    }

    public void setRetryable(boolean retryable) {
        isRetryable = retryable;
    }

    public String getRetryUserText() {
        return retryUserText;
    }

    public void setRetryUserText(String retryUserText) {
        this.retryUserText = retryUserText;
    }

    /**
     * Converts this ChatMessage instance into a JSONObject for persistence.
     */
    public JSONObject toJsonObject() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("id", id);
        obj.put("sender", sender.name());
        obj.put("text", text);
        obj.put("timestamp", timestamp);
        obj.put("isError", isError);
        obj.put("isRecipeAdded", isRecipeAdded);
        obj.put("isRecipeCancelled", isRecipeCancelled);
        obj.put("isRetryable", isRetryable);
        if (retryUserText != null) {
            obj.put("retryUserText", retryUserText);
        }

        if (proposedRecipe != null) {
            obj.put("proposedRecipe", proposedRecipe.toJsonObject());
        }
        return obj;
    }

    /**
     * Reconstructs a ChatMessage instance from a JSONObject.
     */
    public static ChatMessage fromJsonObject(JSONObject obj) {
        if (obj == null) return null;
        try {
            String id = obj.optString("id", String.valueOf(System.currentTimeMillis()));
            String senderStr = obj.optString("sender", Sender.AI.name());
            Sender sender = Sender.AI;
            try {
                sender = Sender.valueOf(senderStr);
            } catch (Exception ignored) {}

            String text = obj.optString("text", "");
            long timestamp = obj.optLong("timestamp", System.currentTimeMillis());
            boolean isError = obj.optBoolean("isError", false);
            boolean isRecipeAdded = obj.optBoolean("isRecipeAdded", false);
            boolean isRecipeCancelled = obj.optBoolean("isRecipeCancelled", false);
            boolean isRetryable = obj.optBoolean("isRetryable", false);
            String retryUserText = obj.has("retryUserText") ? obj.getString("retryUserText") : null;

            TrainingRecipe recipe = null;
            if (obj.has("proposedRecipe")) {
                try {
                    recipe = TrainingRecipe.fromJsonObject(obj.getJSONObject("proposedRecipe"));
                } catch (Exception e) {
                    Log.w(TAG, "Failed to deserialize proposedRecipe in ChatMessage", e);
                }
            }

            return new ChatMessage(id, sender, text, timestamp, isError, recipe, isRecipeAdded, isRecipeCancelled, isRetryable, retryUserText);
        } catch (Exception e) {
            Log.e(TAG, "Failed to parse ChatMessage from JSON", e);
            return null;
        }
    }
}
