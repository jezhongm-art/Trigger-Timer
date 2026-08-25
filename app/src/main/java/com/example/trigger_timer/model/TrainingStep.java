package com.example.trigger_timer.model;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.UUID;

public class TrainingStep {
    private String id;
    private StepType type;
    private int setNumber;          // 1, 2, 3...
    private int durationSeconds;    // For REST, duration in seconds (e.g. 120 = 2:00)
    private String title;           // e.g. "セット 1", "休憩 2分"
    private String note;            // Optional memo (e.g. "目標 10回")

    public TrainingStep() {
        this.id = UUID.randomUUID().toString();
        this.type = StepType.REST;
        this.setNumber = 1;
        this.durationSeconds = 120;
        this.title = "";
        this.note = "";
    }

    public TrainingStep(StepType type, int setNumber, int durationSeconds, String title) {
        this.id = UUID.randomUUID().toString();
        this.type = type;
        this.setNumber = setNumber;
        this.durationSeconds = durationSeconds;
        this.title = title;
        this.note = "";
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public StepType getType() {
        return type;
    }

    public void setType(StepType type) {
        this.type = type;
    }

    public int getSetNumber() {
        return setNumber;
    }

    public void setSetNumber(int setNumber) {
        this.setNumber = setNumber;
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

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
    }

    public String getFormattedDuration() {
        int m = durationSeconds / 60;
        int s = durationSeconds % 60;
        return String.format(java.util.Locale.getDefault(), "%02d:%02d", m, s);
    }

    public JSONObject toJsonObject() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("id", id);
        obj.put("type", type.name());
        obj.put("setNumber", setNumber);
        obj.put("durationSeconds", durationSeconds);
        obj.put("title", title);
        obj.put("note", note);
        return obj;
    }

    public static TrainingStep fromJsonObject(JSONObject obj) throws JSONException {
        TrainingStep step = new TrainingStep();
        if (obj.has("id")) step.setId(obj.getString("id"));
        if (obj.has("type")) step.setType(StepType.valueOf(obj.getString("type")));
        if (obj.has("setNumber")) step.setSetNumber(obj.getInt("setNumber"));
        if (obj.has("durationSeconds")) step.setDurationSeconds(obj.getInt("durationSeconds"));
        if (obj.has("title")) step.setTitle(obj.getString("title"));
        if (obj.has("note")) step.setNote(obj.getString("note"));
        return step;
    }
}
