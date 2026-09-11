package com.example.trigger_timer.ai;

import com.example.trigger_timer.model.MealRecord;
import com.example.trigger_timer.model.TrainingRecipe;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.UUID;

/**
 * Explicit state and lifecycle manager for pending AI proposals (Training Recipes and Meal Records).
 *
 * Separates UI visibility from conversational memory:
 * - UI Cancellation changes state to HIDDEN, retaining the candidate as a revision target.
 * - Explicit user discard or superseding by a new candidate transitions state to DISCARDED.
 * - Confirmation transitions state to CONFIRMED and prevents duplicate saves.
 */
public class PendingCandidate {
    public enum Type {
        RECIPE,
        MEAL
    }

    public enum State {
        DRAFT,      // Initial proposal displayed on UI with action buttons
        HIDDEN,     // Dismissed from UI via "Cancel", but retained as revision target
        EDITING,    // Currently being modified via natural language conversation
        CONFIRMED,  // Saved and committed to persistent storage / calendar
        DISCARDED   // Superseded by newer revision, expired, or explicitly purged by user
    }

    public static final long DEFAULT_MAX_AGE_MS = 30 * 60 * 1000L; // 30 minutes
    public static final int DEFAULT_MAX_TURNS = 10;                // 10 conversation turns

    private final String id;
    private final String messageId;
    private final Type type;
    private State state;
    private TrainingRecipe recipe;
    private MealRecord meal;
    private final long createdAt;
    private long updatedAt;
    private int turnCount;

    public PendingCandidate(String messageId, TrainingRecipe recipe) {
        this(UUID.randomUUID().toString(), messageId, Type.RECIPE, State.DRAFT, recipe, null,
                System.currentTimeMillis(), System.currentTimeMillis(), 0);
    }

    public PendingCandidate(String messageId, MealRecord meal) {
        this(UUID.randomUUID().toString(), messageId, Type.MEAL, State.DRAFT, null, meal,
                System.currentTimeMillis(), System.currentTimeMillis(), 0);
    }

    public PendingCandidate(String id, String messageId, Type type, State state,
                            TrainingRecipe recipe, MealRecord meal,
                            long createdAt, long updatedAt, int turnCount) {
        this.id = id != null ? id : UUID.randomUUID().toString();
        this.messageId = messageId;
        this.type = type;
        this.state = state != null ? state : State.DRAFT;
        this.recipe = recipe;
        this.meal = meal;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.turnCount = turnCount;
    }

    /**
     * Determines whether this pending candidate can be modified by natural language instruction.
     */
    public boolean isModifiable() {
        return (state == State.DRAFT || state == State.HIDDEN || state == State.EDITING) && !isExpired();
    }

    /**
     * Checks whether this candidate has expired either due to conversational turn distance
     * or elapsed time.
     */
    public boolean isExpired() {
        return turnCount > DEFAULT_MAX_TURNS || (System.currentTimeMillis() - updatedAt) > DEFAULT_MAX_AGE_MS;
    }

    public boolean isConfirmed() {
        return state == State.CONFIRMED;
    }

    public boolean isDiscarded() {
        return state == State.DISCARDED;
    }

    public void incrementTurnCount() {
        this.turnCount++;
        this.updatedAt = System.currentTimeMillis();
    }

    public void markHidden() {
        if (state == State.DRAFT || state == State.EDITING) {
            this.state = State.HIDDEN;
            this.updatedAt = System.currentTimeMillis();
        }
    }

    public void markEditing() {
        if (isModifiable()) {
            this.state = State.EDITING;
            this.updatedAt = System.currentTimeMillis();
        }
    }

    public void markConfirmed() {
        this.state = State.CONFIRMED;
        this.updatedAt = System.currentTimeMillis();
    }

    public void markDiscarded() {
        this.state = State.DISCARDED;
        this.updatedAt = System.currentTimeMillis();
    }

    public String getId() {
        return id;
    }

    public String getMessageId() {
        return messageId;
    }

    public Type getType() {
        return type;
    }

    public State getState() {
        return state;
    }

    public void setState(State state) {
        this.state = state;
        this.updatedAt = System.currentTimeMillis();
    }

    public TrainingRecipe getRecipe() {
        return recipe;
    }

    public void setRecipe(TrainingRecipe recipe) {
        this.recipe = recipe;
        this.updatedAt = System.currentTimeMillis();
    }

    public MealRecord getMeal() {
        return meal;
    }

    public void setMeal(MealRecord meal) {
        this.meal = meal;
        this.updatedAt = System.currentTimeMillis();
    }

    public long getCreatedAt() {
        return createdAt;
    }

    public long getUpdatedAt() {
        return updatedAt;
    }

    public int getTurnCount() {
        return turnCount;
    }

    public void setTurnCount(int turnCount) {
        this.turnCount = turnCount;
    }

    public JSONObject toJsonObject() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("id", id);
        obj.put("messageId", messageId);
        obj.put("type", type.name());
        obj.put("state", state.name());
        obj.put("createdAt", createdAt);
        obj.put("updatedAt", updatedAt);
        obj.put("turnCount", turnCount);
        if (recipe != null) {
            obj.put("recipe", recipe.toJsonObject());
        }
        if (meal != null) {
            obj.put("meal", meal.toJsonObject());
        }
        return obj;
    }

    public static PendingCandidate fromJsonObject(JSONObject obj) {
        if (obj == null) return null;
        try {
            String id = obj.optString("id", UUID.randomUUID().toString());
            String messageId = obj.optString("messageId", null);
            Type type = Type.valueOf(obj.optString("type", Type.RECIPE.name()));
            State state = State.valueOf(obj.optString("state", State.DRAFT.name()));
            long createdAt = obj.optLong("createdAt", System.currentTimeMillis());
            long updatedAt = obj.optLong("updatedAt", System.currentTimeMillis());
            int turnCount = obj.optInt("turnCount", 0);

            TrainingRecipe recipe = null;
            if (obj.has("recipe")) {
                recipe = TrainingRecipe.fromJsonObject(obj.getJSONObject("recipe"));
            }

            MealRecord meal = null;
            if (obj.has("meal")) {
                meal = MealRecord.fromJsonObject(obj.getJSONObject("meal"));
            }

            return new PendingCandidate(id, messageId, type, state, recipe, meal, createdAt, updatedAt, turnCount);
        } catch (Exception e) {
            return null;
        }
    }
}
