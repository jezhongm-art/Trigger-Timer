package com.example.trigger_timer.model;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.UUID;

public class TrainingStep {
    private String id;
    private String exerciseId;
    private String exerciseName;
    private int setNumber;              // e.g. 1
    private int totalSetsInExercise;    // e.g. 3
    private StepType type;              // SET or REST
    private int durationSeconds;        // For REST, duration in seconds (e.g. 120)
    private String title;               // e.g. "懸垂 - セット 1", "休憩 02:00"

    public TrainingStep() {
        this.id = UUID.randomUUID().toString();
        this.exerciseId = "";
        this.exerciseName = "";
        this.setNumber = 1;
        this.totalSetsInExercise = 1;
        this.type = StepType.REST;
        this.durationSeconds = 120;
        this.title = "";
    }

    public TrainingStep(StepType type, int setNumber, int durationSeconds, String title) {
        this.id = UUID.randomUUID().toString();
        this.exerciseId = "";
        this.exerciseName = title;
        this.setNumber = setNumber;
        this.totalSetsInExercise = setNumber;
        this.type = type;
        this.durationSeconds = durationSeconds;
        this.title = title;
    }

    public TrainingStep(String exerciseId, String exerciseName, int setNumber, int totalSetsInExercise, StepType type, int durationSeconds, String title) {
        this.id = UUID.randomUUID().toString();
        this.exerciseId = exerciseId;
        this.exerciseName = exerciseName;
        this.setNumber = setNumber;
        this.totalSetsInExercise = totalSetsInExercise;
        this.type = type;
        this.durationSeconds = durationSeconds;
        this.title = title;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getExerciseId() {
        return exerciseId;
    }

    public void setExerciseId(String exerciseId) {
        this.exerciseId = exerciseId;
    }

    public String getExerciseName() {
        return exerciseName;
    }

    public void setExerciseName(String exerciseName) {
        this.exerciseName = exerciseName;
    }

    public int getSetNumber() {
        return setNumber;
    }

    public void setSetNumber(int setNumber) {
        this.setNumber = setNumber;
    }

    public int getTotalSetsInExercise() {
        return totalSetsInExercise;
    }

    public void setTotalSetsInExercise(int totalSetsInExercise) {
        this.totalSetsInExercise = totalSetsInExercise;
    }

    public StepType getType() {
        return type;
    }

    public void setType(StepType type) {
        this.type = type;
    }

    public int getDurationSeconds() {
        return durationSeconds;
    }

    public void setDurationSeconds(int durationSeconds) {
        this.durationSeconds = durationSeconds;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getFormattedDuration() {
        int m = durationSeconds / 60;
        int s = durationSeconds % 60;
        return String.format(java.util.Locale.getDefault(), "%02d:%02d", m, s);
    }

    public JSONObject toJsonObject() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("id", id);
        obj.put("exerciseId", exerciseId);
        obj.put("exerciseName", exerciseName);
        obj.put("setNumber", setNumber);
        obj.put("totalSetsInExercise", totalSetsInExercise);
        obj.put("type", type.name());
        obj.put("durationSeconds", durationSeconds);
        obj.put("title", title);
        return obj;
    }

    public static TrainingStep fromJsonObject(JSONObject obj) throws JSONException {
        TrainingStep step = new TrainingStep();
        if (obj.has("id")) step.setId(obj.getString("id"));
        if (obj.has("exerciseId")) step.setExerciseId(obj.getString("exerciseId"));
        if (obj.has("exerciseName")) step.setExerciseName(obj.getString("exerciseName"));
        if (obj.has("setNumber")) step.setSetNumber(obj.getInt("setNumber"));
        if (obj.has("totalSetsInExercise")) step.setTotalSetsInExercise(obj.getInt("totalSetsInExercise"));
        if (obj.has("type")) step.setType(StepType.valueOf(obj.getString("type")));
        if (obj.has("durationSeconds")) step.setDurationSeconds(obj.getInt("durationSeconds"));
        if (obj.has("title")) step.setTitle(obj.getString("title"));
        return step;
    }
}
