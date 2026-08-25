package com.example.trigger_timer.model;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class TrainingRecipe {
    private String id;
    private String name;
    private String description;
    private List<TrainingStep> steps;
    private long createdAt;
    private long updatedAt;

    public TrainingRecipe() {
        this.id = UUID.randomUUID().toString();
        this.name = "";
        this.description = "";
        this.steps = new ArrayList<>();
        this.createdAt = System.currentTimeMillis();
        this.updatedAt = System.currentTimeMillis();
    }

    public TrainingRecipe(String name, String description) {
        this.id = UUID.randomUUID().toString();
        this.name = name;
        this.description = description;
        this.steps = new ArrayList<>();
        this.createdAt = System.currentTimeMillis();
        this.updatedAt = System.currentTimeMillis();
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public List<TrainingStep> getSteps() {
        return steps;
    }

    public void setSteps(List<TrainingStep> steps) {
        this.steps = steps;
    }

    public long getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(long createdAt) {
        this.createdAt = createdAt;
    }

    public long getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(long updatedAt) {
        this.updatedAt = updatedAt;
    }

    public int getTotalSets() {
        int count = 0;
        for (TrainingStep s : steps) {
            if (s.getType() == StepType.SET) {
                count++;
            }
        }
        return count;
    }

    public int getTotalRestSeconds() {
        int total = 0;
        for (TrainingStep s : steps) {
            if (s.getType() == StepType.REST) {
                total += s.getDurationSeconds();
            }
        }
        return total;
    }

    public String getSummaryText() {
        int sets = getTotalSets();
        int totalRestSec = getTotalRestSeconds();
        int m = totalRestSec / 60;
        int s = totalRestSec % 60;
        String restStr = (m > 0 ? m + "分" : "") + (s > 0 ? s + "秒" : "");
        if (restStr.isEmpty()) restStr = "0秒";
        return sets + "セット / 休憩合計 " + restStr;
    }

    public JSONObject toJsonObject() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("id", id);
        obj.put("name", name);
        obj.put("description", description);
        obj.put("createdAt", createdAt);
        obj.put("updatedAt", updatedAt);

        JSONArray arr = new JSONArray();
        for (TrainingStep step : steps) {
            arr.put(step.toJsonObject());
        }
        obj.put("steps", arr);
        return obj;
    }

    public static TrainingRecipe fromJsonObject(JSONObject obj) throws JSONException {
        TrainingRecipe recipe = new TrainingRecipe();
        if (obj.has("id")) recipe.setId(obj.getString("id"));
        if (obj.has("name")) recipe.setName(obj.getString("name"));
        if (obj.has("description")) recipe.setDescription(obj.getString("description"));
        if (obj.has("createdAt")) recipe.setCreatedAt(obj.getLong("createdAt"));
        if (obj.has("updatedAt")) recipe.setUpdatedAt(obj.getLong("updatedAt"));

        List<TrainingStep> stepList = new ArrayList<>();
        if (obj.has("steps")) {
            JSONArray arr = obj.getJSONArray("steps");
            for (int i = 0; i < arr.length(); i++) {
                stepList.add(TrainingStep.fromJsonObject(arr.getJSONObject(i)));
            }
        }
        recipe.setSteps(stepList);
        return recipe;
    }

    /**
     * Creates a deep copy of this recipe with a new ID and updated title.
     */
    public TrainingRecipe createDuplicate() {
        TrainingRecipe copy = new TrainingRecipe();
        copy.setName(this.name + " (コピー)");
        copy.setDescription(this.description);
        List<TrainingStep> copiedSteps = new ArrayList<>();
        for (TrainingStep step : this.steps) {
            TrainingStep newStep = new TrainingStep(step.getType(), step.getSetNumber(), step.getDurationSeconds(), step.getTitle());
            newStep.setNote(step.getNote());
            copiedSteps.add(newStep);
        }
        copy.setSteps(copiedSteps);
        return copy;
    }
}
