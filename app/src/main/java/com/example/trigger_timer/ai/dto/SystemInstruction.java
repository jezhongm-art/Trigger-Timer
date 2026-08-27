package com.example.trigger_timer.ai.dto;

import com.google.gson.annotations.SerializedName;

import java.util.ArrayList;
import java.util.List;

public class SystemInstruction {
    @SerializedName("parts")
    private List<Part> parts = new ArrayList<>();

    public SystemInstruction() {}

    public SystemInstruction(String text) {
        this.parts = new ArrayList<>();
        this.parts.add(new Part(text));
    }

    public List<Part> getParts() {
        return parts;
    }

    public void setParts(List<Part> parts) {
        this.parts = parts;
    }
}
