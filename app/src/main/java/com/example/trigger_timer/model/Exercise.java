package com.example.trigger_timer.model;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class Exercise {
    private String id;
    private String name;                        // e.g. "懸垂", "ダンベルロウ"
    private List<ExerciseSetConfig> sets;       // List of set configs with individual intervals
    private String note;                        // e.g. "自重 or +10kg"

    public Exercise() {
        this.id = UUID.randomUUID().toString();
        this.name = "";
        this.sets = new ArrayList<>();
        this.note = "";
        // Default 3 sets (each 90s interval)
        for (int i = 1; i <= 3; i++) {
            this.sets.add(new ExerciseSetConfig(i, 90));
        }
    }

    public Exercise(String name, int setCount, int intervalSeconds) {
        this.id = UUID.randomUUID().toString();
        this.name = name;
        this.sets = new ArrayList<>();
        this.note = "";
        int count = Math.max(1, setCount);
        for (int i = 1; i <= count; i++) {
            this.sets.add(new ExerciseSetConfig(i, intervalSeconds));
        }
    }

    public Exercise(String name, List<ExerciseSetConfig> sets) {
        this.id = UUID.randomUUID().toString();
        this.name = name;
        this.sets = (sets != null && !sets.isEmpty()) ? sets : new ArrayList<>();
        this.note = "";
        if (this.sets.isEmpty()) {
            this.sets.add(new ExerciseSetConfig(1, 90));
        }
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

    public List<ExerciseSetConfig> getSets() {
        return sets;
    }

    public void setSets(List<ExerciseSetConfig> sets) {
        this.sets = sets;
        reindexSets();
    }

    public int getSetCount() {
        return sets != null ? sets.size() : 0;
    }

    public void updateSetCount(int newCount, int defaultInterval) {
        if (newCount < 1) newCount = 1;
        if (sets == null) sets = new ArrayList<>();

        if (newCount > sets.size()) {
            int toAdd = newCount - sets.size();
            for (int i = 0; i < toAdd; i++) {
                int nextSetNum = sets.size() + 1;
                sets.add(new ExerciseSetConfig(nextSetNum, defaultInterval));
            }
        } else if (newCount < sets.size()) {
            while (sets.size() > newCount) {
                sets.remove(sets.size() - 1);
            }
        }
        reindexSets();
    }

    public int getIntervalForSet(int setIndex) {
        if (sets != null && setIndex >= 0 && setIndex < sets.size()) {
            return sets.get(setIndex).getIntervalAfterSeconds();
        }
        return 90;
    }

    public void setIntervalForSet(int setIndex, int intervalSeconds) {
        if (sets != null && setIndex >= 0 && setIndex < sets.size()) {
            sets.get(setIndex).setIntervalAfterSeconds(intervalSeconds);
        }
    }

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
    }

    private void reindexSets() {
        if (sets != null) {
            for (int i = 0; i < sets.size(); i++) {
                sets.get(i).setSetNumber(i + 1);
            }
        }
    }

    public String getSummaryText() {
        if (sets == null || sets.isEmpty()) return "0セット";
        int count = sets.size();

        // Check if all intervals are the same
        boolean allSame = true;
        int firstInterval = sets.get(0).getIntervalAfterSeconds();
        for (int i = 1; i < sets.size(); i++) {
            if (sets.get(i).getIntervalAfterSeconds() != firstInterval) {
                allSame = false;
                break;
            }
        }

        if (allSame) {
            return count + "セット / インターバル " + sets.get(0).getFormattedInterval();
        } else {
            return count + "セット (セット別インターバル: " + sets.get(0).getFormattedInterval() + "〜" + sets.get(sets.size() - 1).getFormattedInterval() + ")";
        }
    }

    public JSONObject toJsonObject() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("id", id);
        obj.put("name", name);
        obj.put("note", note);

        JSONArray arr = new JSONArray();
        if (sets != null) {
            for (ExerciseSetConfig sc : sets) {
                arr.put(sc.toJsonObject());
            }
        }
        obj.put("sets", arr);
        return obj;
    }

    public static Exercise fromJsonObject(JSONObject obj) throws JSONException {
        Exercise ex = new Exercise();
        if (obj.has("id")) ex.setId(obj.getString("id"));
        if (obj.has("name")) ex.setName(obj.getString("name"));
        if (obj.has("note")) ex.setNote(obj.getString("note"));

        List<ExerciseSetConfig> setList = new ArrayList<>();
        if (obj.has("sets")) {
            JSONArray arr = obj.getJSONArray("sets");
            for (int i = 0; i < arr.length(); i++) {
                setList.add(ExerciseSetConfig.fromJsonObject(arr.getJSONObject(i)));
            }
        } else if (obj.has("setCount")) {
            // Backward compatibility for old format: setCount + intervalSeconds
            int count = obj.optInt("setCount", 3);
            int interval = obj.optInt("intervalSeconds", 90);
            int lastInterval = obj.optInt("lastSetIntervalSeconds", interval);
            for (int i = 1; i <= count; i++) {
                int sec = (i == count) ? lastInterval : interval;
                setList.add(new ExerciseSetConfig(i, sec));
            }
        }
        ex.setSets(setList);
        return ex;
    }

    public Exercise createCopy() {
        List<ExerciseSetConfig> copiedSets = new ArrayList<>();
        if (this.sets != null) {
            for (ExerciseSetConfig sc : this.sets) {
                copiedSets.add(sc.createCopy());
            }
        }
        Exercise copy = new Exercise(this.name, copiedSets);
        copy.setNote(this.note);
        return copy;
    }
}
