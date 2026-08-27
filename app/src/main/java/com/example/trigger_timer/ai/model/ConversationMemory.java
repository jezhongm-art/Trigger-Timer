package com.example.trigger_timer.ai.model;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Represents structured long-term memory extracted from previous conversations.
 * Stores user preferences, goals, decisions, and overall summary without duplicating raw recipe data.
 */
public class ConversationMemory {
    private String summary;
    private List<String> preferences;
    private List<String> goals;
    private List<String> decisions;
    private long updatedAt;

    public ConversationMemory() {
        this.summary = "";
        this.preferences = new ArrayList<>();
        this.goals = new ArrayList<>();
        this.decisions = new ArrayList<>();
        this.updatedAt = System.currentTimeMillis();
    }

    public ConversationMemory(String summary, List<String> preferences, List<String> goals, List<String> decisions) {
        this.summary = summary != null ? summary : "";
        this.preferences = preferences != null ? preferences : new ArrayList<>();
        this.goals = goals != null ? goals : new ArrayList<>();
        this.decisions = decisions != null ? decisions : new ArrayList<>();
        this.updatedAt = System.currentTimeMillis();
    }

    public String getSummary() {
        return summary;
    }

    public void setSummary(String summary) {
        this.summary = summary;
    }

    public List<String> getPreferences() {
        return preferences;
    }

    public void setPreferences(List<String> preferences) {
        this.preferences = preferences;
    }

    public List<String> getGoals() {
        return goals;
    }

    public void setGoals(List<String> goals) {
        this.goals = goals;
    }

    public List<String> getDecisions() {
        return decisions;
    }

    public void setDecisions(List<String> decisions) {
        this.decisions = decisions;
    }

    public long getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(long updatedAt) {
        this.updatedAt = updatedAt;
    }

    public boolean isEmpty() {
        return (summary == null || summary.trim().isEmpty())
                && (preferences == null || preferences.isEmpty())
                && (goals == null || goals.isEmpty())
                && (decisions == null || decisions.isEmpty());
    }

    /**
     * Formats memory into a compact structured string for Gemini prompt injection.
     */
    public String toPromptContextText() {
        if (isEmpty()) return "";

        StringBuilder sb = new StringBuilder();
        sb.append("【ユーザーの長期記憶・過去の対話要約】\n");
        if (summary != null && !summary.trim().isEmpty()) {
            sb.append("■ 全体要約: ").append(summary.trim()).append("\n");
        }
        if (goals != null && !goals.isEmpty()) {
            sb.append("■ ユーザーの目標:\n");
            for (String g : goals) {
                if (g != null && !g.trim().isEmpty()) {
                    sb.append("  - ").append(g.trim()).append("\n");
                }
            }
        }
        if (preferences != null && !preferences.isEmpty()) {
            sb.append("■ ユーザーの好み・傾向:\n");
            for (String p : preferences) {
                if (p != null && !p.trim().isEmpty()) {
                    sb.append("  - ").append(p.trim()).append("\n");
                }
            }
        }
        if (decisions != null && !decisions.isEmpty()) {
            sb.append("■ 重要な合意・決定事項:\n");
            for (String d : decisions) {
                if (d != null && !d.trim().isEmpty()) {
                    sb.append("  - ").append(d.trim()).append("\n");
                }
            }
        }
        return sb.toString();
    }

    public JSONObject toJsonObject() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("summary", summary);

        JSONArray prefArr = new JSONArray();
        if (preferences != null) {
            for (String p : preferences) prefArr.put(p);
        }
        obj.put("preferences", prefArr);

        JSONArray goalArr = new JSONArray();
        if (goals != null) {
            for (String g : goals) goalArr.put(g);
        }
        obj.put("goals", goalArr);

        JSONArray decArr = new JSONArray();
        if (decisions != null) {
            for (String d : decisions) decArr.put(d);
        }
        obj.put("decisions", decArr);

        obj.put("updatedAt", updatedAt);
        return obj;
    }

    public static ConversationMemory fromJsonObject(JSONObject obj) {
        if (obj == null) return new ConversationMemory();
        ConversationMemory memory = new ConversationMemory();
        memory.setSummary(obj.optString("summary", ""));

        List<String> prefList = new ArrayList<>();
        JSONArray prefArr = obj.optJSONArray("preferences");
        if (prefArr != null) {
            for (int i = 0; i < prefArr.length(); i++) {
                prefList.add(prefArr.optString(i));
            }
        }
        memory.setPreferences(prefList);

        List<String> goalList = new ArrayList<>();
        JSONArray goalArr = obj.optJSONArray("goals");
        if (goalArr != null) {
            for (int i = 0; i < goalArr.length(); i++) {
                goalList.add(goalArr.optString(i));
            }
        }
        memory.setGoals(goalList);

        List<String> decList = new ArrayList<>();
        JSONArray decArr = obj.optJSONArray("decisions");
        if (decArr != null) {
            for (int i = 0; i < decArr.length(); i++) {
                decList.add(decArr.optString(i));
            }
        }
        memory.setDecisions(decList);

        memory.setUpdatedAt(obj.optLong("updatedAt", System.currentTimeMillis()));
        return memory;
    }
}
