package com.example.trigger_timer.ai;

/**
 * Represents a single message in the AI chat conversation.
 */
public class ChatMessage {
    public enum Sender {
        USER,
        AI,
        SYSTEM
    }

    private final String id;
    private final Sender sender;
    private final String text;
    private final long timestamp;
    private boolean isError;

    public ChatMessage(Sender sender, String text) {
        this(sender, text, false);
    }

    public ChatMessage(Sender sender, String text, boolean isError) {
        this.id = String.valueOf(System.currentTimeMillis()) + "_" + Math.random();
        this.sender = sender;
        this.text = text;
        this.timestamp = System.currentTimeMillis();
        this.isError = isError;
    }

    public String getId() {
        return id;
    }

    public Sender getSender() {
        return sender;
    }

    public String getText() {
        return text;
    }

    public long getTimestamp() {
        return timestamp;
    }

    public boolean isError() {
        return isError;
    }

    public void setError(boolean error) {
        isError = error;
    }
}
