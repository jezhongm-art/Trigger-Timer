package com.example.trigger_timer.model;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class TriggerEvent {
    public enum EventType {
        VOLUME_UP,
        VOLUME_DOWN,
        UNKNOWN
    }

    public enum SourceType {
        KEY_EVENT,
        MEDIA_SESSION_VOLUME_PROVIDER,
        CONTENT_OBSERVER_VOLUME,
        BROADCAST_RECEIVER
    }

    private final EventType eventType;
    private final SourceType sourceType;
    private final long timestamp;
    private final String detail;

    public TriggerEvent(EventType eventType, SourceType sourceType, String detail) {
        this.eventType = eventType;
        this.sourceType = sourceType;
        this.timestamp = System.currentTimeMillis();
        this.detail = detail != null ? detail : "";
    }

    public EventType getEventType() {
        return eventType;
    }

    public SourceType getSourceType() {
        return sourceType;
    }

    public long getTimestamp() {
        return timestamp;
    }

    public String getDetail() {
        return detail;
    }

    public String getFormattedTime() {
        SimpleDateFormat sdf = new SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault());
        return sdf.format(new Date(timestamp));
    }

    public String getDisplayName() {
        switch (eventType) {
            case VOLUME_UP:
                return "Volume UP detected";
            case VOLUME_DOWN:
                return "Volume DOWN detected";
            default:
                return "Unknown Event";
        }
    }

    public String getSourceDisplayName() {
        switch (sourceType) {
            case KEY_EVENT:
                return "KeyEvent (Foreground)";
            case MEDIA_SESSION_VOLUME_PROVIDER:
                return "MediaSession (VolumeProvider)";
            case CONTENT_OBSERVER_VOLUME:
                return "ContentObserver (Audio Stream)";
            case BROADCAST_RECEIVER:
                return "Broadcast (VOLUME_CHANGED)";
            default:
                return "Unknown Source";
        }
    }

    @Override
    public String toString() {
        return "[" + getFormattedTime() + "] " + getDisplayName() + " via " + getSourceDisplayName() +
                (detail.isEmpty() ? "" : " (" + detail + ")");
    }
}
