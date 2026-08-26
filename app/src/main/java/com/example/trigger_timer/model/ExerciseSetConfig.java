package com.example.trigger_timer.model;

import org.json.JSONException;
import org.json.JSONObject;

public class ExerciseSetConfig {
    private int setNumber;              // 1, 2, 3...
    private int intervalAfterSeconds;   // Duration in seconds after this set (e.g. 120)
    private String note;                // Optional note (e.g. "目標 10回")

    public ExerciseSetConfig() {
        this.setNumber = 1;
        this.intervalAfterSeconds = 90;
        this.note = "";
    }

    public ExerciseSetConfig(int setNumber, int intervalAfterSeconds) {
        this.setNumber = setNumber;
        this.intervalAfterSeconds = intervalAfterSeconds;
        this.note = "";
    }

    public int getSetNumber() {
        return setNumber;
    }

    public void setSetNumber(int setNumber) {
        this.setNumber = setNumber;
    }

    public int getIntervalAfterSeconds() {
        return intervalAfterSeconds;
    }

    public void setIntervalAfterSeconds(int intervalAfterSeconds) {
        this.intervalAfterSeconds = Math.max(0, intervalAfterSeconds);
    }

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
    }

    public String getFormattedInterval() {
        int m = intervalAfterSeconds / 60;
        int s = intervalAfterSeconds % 60;
        return String.format(java.util.Locale.getDefault(), "%02d:%02d", m, s);
    }

    public JSONObject toJsonObject() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("setNumber", setNumber);
        obj.put("intervalAfterSeconds", intervalAfterSeconds);
        obj.put("note", note);
        return obj;
    }

    public static ExerciseSetConfig fromJsonObject(JSONObject obj) throws JSONException {
        ExerciseSetConfig config = new ExerciseSetConfig();
        if (obj.has("setNumber")) config.setSetNumber(obj.getInt("setNumber"));
        if (obj.has("intervalAfterSeconds")) config.setIntervalAfterSeconds(obj.getInt("intervalAfterSeconds"));
        if (obj.has("note")) config.setNote(obj.getString("note"));
        return config;
    }

    public ExerciseSetConfig createCopy() {
        ExerciseSetConfig copy = new ExerciseSetConfig(this.setNumber, this.intervalAfterSeconds);
        copy.setNote(this.note);
        return copy;
    }
}
