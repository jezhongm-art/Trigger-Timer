package com.example.trigger_timer.ai.dto;

import com.google.gson.annotations.SerializedName;

import java.util.ArrayList;
import java.util.List;

public class GeminiApiRequest {
    @SerializedName("system_instruction")
    private SystemInstruction systemInstruction;

    @SerializedName("contents")
    private List<Content> contents = new ArrayList<>();

    @SerializedName("generationConfig")
    private GenerationConfig generationConfig;

    public GeminiApiRequest() {}

    public SystemInstruction getSystemInstruction() {
        return systemInstruction;
    }

    public void setSystemInstruction(SystemInstruction systemInstruction) {
        this.systemInstruction = systemInstruction;
    }

    public void setSystemInstructionText(String text) {
        if (text != null && !text.trim().isEmpty()) {
            this.systemInstruction = new SystemInstruction(text.trim());
        } else {
            this.systemInstruction = null;
        }
    }

    public List<Content> getContents() {
        return contents;
    }

    public void setContents(List<Content> contents) {
        this.contents = contents;
    }

    public void addContent(Content content) {
        if (this.contents == null) {
            this.contents = new ArrayList<>();
        }
        this.contents.add(content);
    }

    public GenerationConfig getGenerationConfig() {
        return generationConfig;
    }

    public void setGenerationConfig(GenerationConfig generationConfig) {
        this.generationConfig = generationConfig;
    }
}
