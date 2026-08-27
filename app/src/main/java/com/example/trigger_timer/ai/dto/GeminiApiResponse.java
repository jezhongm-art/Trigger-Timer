package com.example.trigger_timer.ai.dto;

import com.google.gson.annotations.SerializedName;

import java.util.List;

public class GeminiApiResponse {
    @SerializedName("candidates")
    private List<Candidate> candidates;

    public GeminiApiResponse() {}

    public List<Candidate> getCandidates() {
        return candidates;
    }

    public void setCandidates(List<Candidate> candidates) {
        this.candidates = candidates;
    }

    public String getFirstCandidateText() {
        if (candidates != null && !candidates.isEmpty()) {
            Candidate first = candidates.get(0);
            if (first != null) {
                return first.extractText();
            }
        }
        return null;
    }
}
