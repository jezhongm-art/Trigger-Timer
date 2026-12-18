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

    // AI-proposed Meal Record for user confirmation
    private com.example.trigger_timer.model.MealRecord proposedMealRecord;
    private boolean isMealSaved = false;
    private boolean isMealDiscarded = false;

    // Attached image thumbnail (Base64 string, legacy / no-Context fallback)
    private String imageBase64;

    // Attached image stored as internal JPEG file (preferred)
    private String imageFilePath;

    // Retry support for network failure
    private boolean isRetryable = false;
    private String retryUserText;

    // Associated PendingCandidate metadata
    private String candidateId;
    private PendingCandidate.State candidateState;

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

    public ChatMessage(Sender sender, String text, com.example.trigger_timer.model.MealRecord proposedMealRecord) {
        this(sender, text, false);
        this.proposedMealRecord = proposedMealRecord;
    }

    public ChatMessage(Sender sender, String text, String imageBase64) {
        this(sender, text, false);
        this.imageBase64 = imageBase64;
    }

    public ChatMessage(String id, Sender sender, String text, long timestamp, boolean isError,
                       TrainingRecipe proposedRecipe, boolean isRecipeAdded, boolean isRecipeCancelled,
                       com.example.trigger_timer.model.MealRecord proposedMealRecord, boolean isMealSaved, boolean isMealDiscarded,
                       String imageBase64, boolean isRetryable, String retryUserText) {
        this.id = id;
        this.sender = sender;
        this.text = text != null ? text : "";
        this.timestamp = timestamp;
        this.isError = isError;
        this.proposedRecipe = proposedRecipe;
        this.isRecipeAdded = isRecipeAdded;
        this.isRecipeCancelled = isRecipeCancelled;
        this.proposedMealRecord = proposedMealRecord;
        this.isMealSaved = isMealSaved;
        this.isMealDiscarded = isMealDiscarded;
        this.imageBase64 = imageBase64;
        this.isRetryable = isRetryable;
        this.retryUserText = retryUserText;
    }

    // Backward-compatible constructor
    public ChatMessage(String id, Sender sender, String text, long timestamp, boolean isError,
                       TrainingRecipe proposedRecipe, boolean isRecipeAdded, boolean isRecipeCancelled,
                       boolean isRetryable, String retryUserText) {
        this(id, sender, text, timestamp, isError, proposedRecipe, isRecipeAdded, isRecipeCancelled,
                null, false, false, null, isRetryable, retryUserText);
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

    public boolean hasProposedMealRecord() {
        return proposedMealRecord != null;
    }

    public com.example.trigger_timer.model.MealRecord getProposedMealRecord() {
        return proposedMealRecord;
    }

    public void setProposedMealRecord(com.example.trigger_timer.model.MealRecord proposedMealRecord) {
        this.proposedMealRecord = proposedMealRecord;
    }

    public boolean isMealSaved() {
        return isMealSaved;
    }

    public void setMealSaved(boolean mealSaved) {
        isMealSaved = mealSaved;
    }

    public boolean isMealDiscarded() {
        return isMealDiscarded;
    }

    public void setMealDiscarded(boolean mealDiscarded) {
        isMealDiscarded = mealDiscarded;
    }

    public String getImageBase64() {
        return imageBase64;
    }

    public void setImageBase64(String imageBase64) {
        this.imageBase64 = imageBase64;
    }

    public String getImageFilePath() {
        return imageFilePath;
    }

    public void setImageFilePath(String imageFilePath) {
        this.imageFilePath = imageFilePath;
    }

    public boolean hasImage() {
        return (imageFilePath != null && !imageFilePath.isEmpty())
                || (imageBase64 != null && !imageBase64.isEmpty());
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

    public String getCandidateId() {
        return candidateId;
    }

    public void setCandidateId(String candidateId) {
        this.candidateId = candidateId;
    }

    public PendingCandidate.State getCandidateState() {
        return candidateState;
    }

    public void setCandidateState(PendingCandidate.State candidateState) {
        this.candidateState = candidateState;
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
        obj.put("isMealSaved", isMealSaved);
        obj.put("isMealDiscarded", isMealDiscarded);
        obj.put("isRetryable", isRetryable);
        if (imageFilePath != null && !imageFilePath.isEmpty()) {
            // File-backed images never inline Base64 into SharedPreferences
            obj.put("imageFilePath", imageFilePath);
        } else if (imageBase64 != null) {
            obj.put("imageBase64", imageBase64);
        }
        if (retryUserText != null) {
            obj.put("retryUserText", retryUserText);
        }
        if (candidateId != null) {
            obj.put("candidateId", candidateId);
        }
        if (candidateState != null) {
            obj.put("candidateState", candidateState.name());
        }

        if (proposedRecipe != null) {
            obj.put("proposedRecipe", proposedRecipe.toJsonObject());
        }
        if (proposedMealRecord != null) {
            obj.put("proposedMealRecord", proposedMealRecord.toJsonObject());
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
            boolean isMealSaved = obj.optBoolean("isMealSaved", false);
            boolean isMealDiscarded = obj.optBoolean("isMealDiscarded", false);
            String imageBase64 = obj.has("imageBase64") ? obj.getString("imageBase64") : null;
            String imageFilePath = obj.has("imageFilePath") && !obj.isNull("imageFilePath") ? obj.optString("imageFilePath", null) : null;
            boolean isRetryable = obj.optBoolean("isRetryable", false);
            String retryUserText = obj.has("retryUserText") ? obj.getString("retryUserText") : null;

            String candidateId = obj.optString("candidateId", null);
            PendingCandidate.State candidateState = null;
            if (obj.has("candidateState")) {
                try {
                    candidateState = PendingCandidate.State.valueOf(obj.getString("candidateState"));
                } catch (Exception ignored) {}
            }

            TrainingRecipe recipe = null;
            if (obj.has("proposedRecipe")) {
                try {
                    recipe = TrainingRecipe.fromJsonObject(obj.getJSONObject("proposedRecipe"));
                } catch (Exception e) {
                    Log.w(TAG, "Failed to deserialize proposedRecipe in ChatMessage", e);
                }
            }

            com.example.trigger_timer.model.MealRecord meal = null;
            if (obj.has("proposedMealRecord")) {
                try {
                    meal = com.example.trigger_timer.model.MealRecord.fromJsonObject(obj.getJSONObject("proposedMealRecord"));
                } catch (Exception e) {
                    Log.w(TAG, "Failed to deserialize proposedMealRecord in ChatMessage", e);
                }
            }

            if (candidateState == null) {
                if (isRecipeAdded || isMealSaved) {
                    candidateState = PendingCandidate.State.CONFIRMED;
                } else if (isRecipeCancelled || isMealDiscarded) {
                    candidateState = PendingCandidate.State.HIDDEN;
                } else if (recipe != null || meal != null) {
                    candidateState = PendingCandidate.State.DRAFT;
                }
            }

            ChatMessage msg = new ChatMessage(id, sender, text, timestamp, isError,
                    recipe, isRecipeAdded, isRecipeCancelled,
                    meal, isMealSaved, isMealDiscarded,
                    imageBase64, isRetryable, retryUserText);
            msg.setCandidateId(candidateId);
            msg.setCandidateState(candidateState);
            msg.setImageFilePath(imageFilePath);
            return msg;
        } catch (Exception e) {
            Log.e(TAG, "Failed to parse ChatMessage from JSON", e);
            return null;
        }
    }
}
