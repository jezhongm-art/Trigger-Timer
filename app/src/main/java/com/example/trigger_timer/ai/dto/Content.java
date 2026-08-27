package com.example.trigger_timer.ai.dto;

import com.google.gson.annotations.SerializedName;

import java.util.ArrayList;
import java.util.List;

public class Content {
    @SerializedName("role")
    private String role;

    @SerializedName("parts")
    private List<Part> parts = new ArrayList<>();

    public Content() {}

    public Content(String role, List<Part> parts) {
        this.role = role;
        this.parts = parts;
    }

    public Content(String role, String text) {
        this.role = role;
        this.parts = new ArrayList<>();
        this.parts.add(new Part(text));
    }

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }

    public List<Part> getParts() {
        return parts;
    }

    public void setParts(List<Part> parts) {
        this.parts = parts;
    }
}
