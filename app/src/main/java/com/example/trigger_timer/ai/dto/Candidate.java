package com.example.trigger_timer.ai.dto;

import com.google.gson.annotations.SerializedName;

public class Candidate {
    @SerializedName("content")
    private Content content;

    @SerializedName("finishReason")
    private String finishReason;

    public Candidate() {}

    public Content getContent() {
        return content;
    }

    public void setContent(Content content) {
        this.content = content;
    }

    public String getFinishReason() {
        return finishReason;
    }

    public void setFinishReason(String finishReason) {
        this.finishReason = finishReason;
    }

    public String extractText() {
        if (content != null && content.getParts() != null) {
            StringBuilder sb = new StringBuilder();
            for (Part p : content.getParts()) {
                if (p != null && p.getText() != null) {
                    sb.append(p.getText());
                }
            }
            return sb.toString();
        }
        return null;
    }
}
