package com.example.trigger_timer.model;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class TrainingRecipe {
    private String id;
    private String name;                // e.g. "上半身トレーニング"
    private String description;         // e.g. "広背筋・腕を中心に実施"
    private List<Exercise> exercises;   // List of exercises in this routine
    private long createdAt;
    private long updatedAt;

    public TrainingRecipe() {
        this.id = UUID.randomUUID().toString();
        this.name = "";
        this.description = "";
        this.exercises = new ArrayList<>();
        this.createdAt = System.currentTimeMillis();
        this.updatedAt = System.currentTimeMillis();
    }

    public TrainingRecipe(String name, String description) {
        this.id = UUID.randomUUID().toString();
        this.name = name;
        this.description = description;
        this.exercises = new ArrayList<>();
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

    public List<Exercise> getExercises() {
        return exercises;
    }

    public void setExercises(List<Exercise> exercises) {
        this.exercises = exercises;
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

    public int getTotalExercises() {
        return exercises != null ? exercises.size() : 0;
    }

    public int getTotalSets() {
        int count = 0;
        if (exercises != null) {
            for (Exercise ex : exercises) {
                count += ex.getSetCount();
            }
        }
        return count;
    }

    public int getTotalRestSeconds() {
        int total = 0;
        if (exercises != null) {
            for (Exercise ex : exercises) {
                if (ex.getSets() != null) {
                    for (ExerciseSetConfig sc : ex.getSets()) {
                        total += sc.getIntervalAfterSeconds();
                    }
                }
            }
        }
        return total;
    }

    public String getSummaryText() {
        int exCount = getTotalExercises();
        int sets = getTotalSets();
        int totalRestSec = getTotalRestSeconds();
        int m = totalRestSec / 60;
        int s = totalRestSec % 60;
        String restStr = (m > 0 ? m + "分" : "") + (s > 0 ? s + "秒" : "");
        if (restStr.isEmpty()) restStr = "0秒";
        return exCount + "種目 / " + sets + "セット (休憩合計 " + restStr + ")";
    }

    /**
     * Generates a flat list of sequential execution steps for the timer engine.
     */
    public List<TrainingStep> generateExecutionSteps() {
        List<TrainingStep> steps = new ArrayList<>();
        if (exercises == null) return steps;

        for (int exIdx = 0; exIdx < exercises.size(); exIdx++) {
            Exercise ex = exercises.get(exIdx);
            int totalSets = ex.getSetCount();

            for (int setNum = 1; setNum <= totalSets; setNum++) {
                // 1. Training Set Step
                TrainingStep setStep = new TrainingStep(
                        ex.getId(),
                        ex.getName(),
                        setNum,
                        totalSets,
                        StepType.SET,
                        0,
                        ex.getName() + " - セット " + setNum
                );
                steps.add(setStep);

                // 2. Interval / Rest Step based on this specific set's intervalAfterSeconds
                int intervalSec = ex.getIntervalForSet(setNum - 1);
                int m = intervalSec / 60;
                int s = intervalSec % 60;
                String timeFormatted = String.format(java.util.Locale.getDefault(), "%02d:%02d", m, s);

                String restTitle = (setNum == totalSets && exIdx < exercises.size() - 1)
                        ? "種目間休憩 " + timeFormatted
                        : "インターバル " + timeFormatted;

                TrainingStep restStep = new TrainingStep(
                        ex.getId(),
                        ex.getName(),
                        setNum,
                        totalSets,
                        StepType.REST,
                        intervalSec,
                        restTitle
                );
                steps.add(restStep);
            }
        }
        return steps;
    }

    public JSONObject toJsonObject() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("id", id);
        obj.put("name", name);
        obj.put("description", description);
        obj.put("createdAt", createdAt);
        obj.put("updatedAt", updatedAt);

        JSONArray arr = new JSONArray();
        if (exercises != null) {
            for (Exercise ex : exercises) {
                arr.put(ex.toJsonObject());
            }
        }
        obj.put("exercises", arr);
        return obj;
    }

    public static TrainingRecipe fromJsonObject(JSONObject obj) throws JSONException {
        TrainingRecipe recipe = new TrainingRecipe();
        if (obj.has("id")) recipe.setId(obj.getString("id"));
        if (obj.has("name")) recipe.setName(obj.getString("name"));
        if (obj.has("description")) recipe.setDescription(obj.getString("description"));
        if (obj.has("createdAt")) recipe.setCreatedAt(obj.getLong("createdAt"));
        if (obj.has("updatedAt")) recipe.setUpdatedAt(obj.getLong("updatedAt"));

        List<Exercise> exList = new ArrayList<>();
        if (obj.has("exercises")) {
            JSONArray arr = obj.getJSONArray("exercises");
            for (int i = 0; i < arr.length(); i++) {
                exList.add(Exercise.fromJsonObject(arr.getJSONObject(i)));
            }
        } else if (obj.has("steps")) {
            // Backward compatibility migration from old flat step model
            JSONArray stepsArr = obj.getJSONArray("steps");
            int totalSets = 0;
            int commonInterval = 120;
            for (int i = 0; i < stepsArr.length(); i++) {
                JSONObject s = stepsArr.getJSONObject(i);
                if ("SET".equals(s.optString("type"))) {
                    totalSets++;
                } else if ("REST".equals(s.optString("type"))) {
                    commonInterval = s.optInt("durationSeconds", 120);
                }
            }
            if (totalSets > 0) {
                Exercise legacyEx = new Exercise(recipe.getName(), totalSets, commonInterval);
                exList.add(legacyEx);
            }
        }
        recipe.setExercises(exList);
        return recipe;
    }

    public TrainingRecipe createDuplicate() {
        TrainingRecipe copy = new TrainingRecipe();
        copy.setName(this.name + " (コピー)");
        copy.setDescription(this.description);
        List<Exercise> copiedExercises = new ArrayList<>();
        if (this.exercises != null) {
            for (Exercise ex : this.exercises) {
                copiedExercises.add(ex.createCopy());
            }
        }
        copy.setExercises(copiedExercises);
        return copy;
    }
}
