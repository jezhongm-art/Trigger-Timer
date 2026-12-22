package com.example.trigger_timer.manager;

import android.view.KeyEvent;

import com.example.trigger_timer.model.TriggerEvent;

/**
 * Pure Java state machine for generic earphone/device volume trigger detection.
 * Handles safe anchor clamping, suppression windows, Bluetooth AVRCP delayed echo-back filtering,
 * device-switch jump ignoring, multi-path deduplication, and direction-aware debouncing.
 */
public class VolumeTriggerEngine {
    public static final long DEFAULT_DEBOUNCE_INTERVAL_MS = 300L;
    public static final long DEFAULT_RESTORE_ECHO_GRACE_MS = 450L;
    public static final long DEFAULT_DEVICE_SWITCH_SUPPRESSION_MS = 800L;

    public enum SuppressionReason {
        NONE,
        RESTORE,
        DEVICE_SWITCH,
        STARTUP,
        MANUAL
    }

    public static final class EvaluationResult {
        private final TriggerEvent.EventType eventType;
        private final int previousVolume;
        private final int currentVolume;
        private final int delta;
        private final String reason;

        private EvaluationResult(
                TriggerEvent.EventType eventType,
                int previousVolume,
                int currentVolume,
                int delta,
                String reason
        ) {
            this.eventType = eventType;
            this.previousVolume = previousVolume;
            this.currentVolume = currentVolume;
            this.delta = delta;
            this.reason = reason;
        }

        public static EvaluationResult triggered(
                TriggerEvent.EventType eventType,
                int previousVolume,
                int currentVolume,
                int delta
        ) {
            return new EvaluationResult(eventType, previousVolume, currentVolume, delta, "triggered");
        }

        public static EvaluationResult ignored(int previousVolume, int currentVolume, String reason) {
            return new EvaluationResult(null, previousVolume, currentVolume, currentVolume - previousVolume, reason);
        }

        public boolean isTriggered() {
            return eventType != null && eventType != TriggerEvent.EventType.UNKNOWN;
        }

        public TriggerEvent.EventType getEventType() {
            return eventType;
        }

        public int getPreviousVolume() {
            return previousVolume;
        }

        public int getCurrentVolume() {
            return currentVolume;
        }

        public int getDelta() {
            return delta;
        }

        public String getReason() {
            return reason;
        }
    }

    private final long debounceIntervalMs;
    private final long restoreEchoGraceMs;

    private int previousVolume = -1;
    private boolean manualSuppressed = false;
    private long suppressionUntilMs = 0L;
    private long restoreEchoGraceUntilMs = 0L;
    private int expectedTargetVolume = -1;
    private SuppressionReason suppressionReason = SuppressionReason.NONE;

    private TriggerEvent.EventType lastAcceptedType = null;
    private long lastAcceptedTimeMs = Long.MIN_VALUE / 4;

    public VolumeTriggerEngine() {
        this(DEFAULT_DEBOUNCE_INTERVAL_MS, DEFAULT_RESTORE_ECHO_GRACE_MS);
    }

    public VolumeTriggerEngine(long debounceIntervalMs, long restoreEchoGraceMs) {
        this.debounceIntervalMs = Math.max(0L, debounceIntervalMs);
        this.restoreEchoGraceMs = Math.max(0L, restoreEchoGraceMs);
    }

    /**
     * Clamps targetVol to [minVol + 1, maxVol - 1] when at least 3 discrete steps exist,
     * ensuring both UP and DOWN actions can produce an observable volume change.
     */
    public static int computeSafeAnchor(int targetVol, int minVol, int maxVol) {
        if (maxVol - minVol >= 2) {
            return Math.max(minVol + 1, Math.min(maxVol - 1, targetVol));
        }
        return targetVol;
    }

    public synchronized void syncVolume(int currentVolume) {
        if (currentVolume >= 0) {
            this.previousVolume = currentVolume;
        }
    }

    public synchronized int getPreviousVolume() {
        return previousVolume;
    }

    public synchronized SuppressionReason getSuppressionReason() {
        return suppressionReason;
    }

    /**
     * Starts or extends a suppression window for volume restore/startup.
     * Never shortens an already-active longer suppression deadline.
     */
    public synchronized void beginSuppression(long nowMs, long durationMs, int expectedTargetVolume) {
        beginSuppression(nowMs, durationMs, expectedTargetVolume, SuppressionReason.RESTORE);
    }

    public synchronized void beginSuppression(
            long nowMs,
            long durationMs,
            int expectedTargetVolume,
            SuppressionReason reason
    ) {
        long candidateUntil = nowMs + Math.max(0L, durationMs);
        if (candidateUntil > this.suppressionUntilMs) {
            this.suppressionUntilMs = candidateUntil;
            this.suppressionReason = reason != null ? reason : SuppressionReason.RESTORE;
        }
        if (expectedTargetVolume >= 0) {
            this.expectedTargetVolume = expectedTargetVolume;
            long graceCandidate = this.suppressionUntilMs + this.restoreEchoGraceMs;
            if (graceCandidate > this.restoreEchoGraceUntilMs) {
                this.restoreEchoGraceUntilMs = graceCandidate;
            }
        }
    }

    /**
     * Suppresses OS volume jumps during audio output device switch (e.g., Speaker <-> Bluetooth).
     */
    public synchronized void beginDeviceSwitchSuppression(long nowMs, long durationMs) {
        long candidateUntil = nowMs + Math.max(0L, durationMs);
        if (candidateUntil > this.suppressionUntilMs) {
            this.suppressionUntilMs = candidateUntil;
            this.suppressionReason = SuppressionReason.DEVICE_SWITCH;
        }
        this.expectedTargetVolume = -1;
        this.restoreEchoGraceUntilMs = 0L;
    }

    public synchronized void setManualSuppression(boolean suppress, int currentVolume) {
        this.manualSuppressed = suppress;
        if (suppress) {
            this.suppressionReason = SuppressionReason.MANUAL;
        } else if (currentVolume >= 0) {
            this.previousVolume = currentVolume;
        }
    }

    public synchronized boolean isSuppressed(long nowMs) {
        return manualSuppressed || nowMs < suppressionUntilMs;
    }

    /**
     * Debounce rule:
     * - Same direction within debounceIntervalMs (<= 300ms by default) is absorbed.
     * - Opposite direction is immediately accepted.
     */
    public synchronized boolean shouldAcceptEvent(TriggerEvent.EventType type, long nowMs) {
        if (type == null || type == TriggerEvent.EventType.UNKNOWN) {
            return false;
        }
        if (lastAcceptedType == type && (nowMs - lastAcceptedTimeMs) <= debounceIntervalMs) {
            return false;
        }
        lastAcceptedType = type;
        lastAcceptedTimeMs = nowMs;
        return true;
    }

    /**
     * Evaluates a volume observation from BroadcastReceiver or ContentObserver.
     */
    public synchronized EvaluationResult evaluateVolumeChange(
            int prevFromIntent,
            int currentVol,
            int minVol,
            int maxVol,
            long nowMs,
            TriggerEvent.SourceType source
    ) {
        int effectivePrev = (previousVolume >= 0)
                ? previousVolume
                : (prevFromIntent >= 0 ? prevFromIntent : currentVol);

        if (isSuppressed(nowMs)) {
            previousVolume = currentVol;
            return EvaluationResult.ignored(effectivePrev, currentVol, "suppressed");
        }

        // Discard Bluetooth AVRCP delayed echo-back returning to expected restore target
        if (expectedTargetVolume >= 0
                && nowMs <= restoreEchoGraceUntilMs
                && currentVol == expectedTargetVolume) {
            previousVolume = currentVol;
            return EvaluationResult.ignored(effectivePrev, currentVol, "restore_echo_back");
        }

        int delta = currentVol - effectivePrev;
        TriggerEvent.EventType candidate = null;

        if (delta > 0) {
            candidate = TriggerEvent.EventType.VOLUME_UP;
        } else if (delta < 0) {
            candidate = TriggerEvent.EventType.VOLUME_DOWN;
        } else if (prevFromIntent >= 0
                && currentVol == prevFromIntent
                && nowMs > restoreEchoGraceUntilMs
                && maxVol > minVol) {
            // Boundary fallback when volume is pinned at max/min and OS still emits VOLUME_CHANGED_ACTION
            if (currentVol >= maxVol) {
                candidate = TriggerEvent.EventType.VOLUME_UP;
            } else if (currentVol <= minVol) {
                candidate = TriggerEvent.EventType.VOLUME_DOWN;
            }
        }

        previousVolume = currentVol;

        if (candidate == null) {
            return EvaluationResult.ignored(effectivePrev, currentVol, "no_change");
        }

        if (!shouldAcceptEvent(candidate, nowMs)) {
            return EvaluationResult.ignored(effectivePrev, currentVol, "debounced");
        }

        return EvaluationResult.triggered(candidate, effectivePrev, currentVol, delta);
    }

    /**
     * Evaluates a hardware/earphone KeyEvent.
     * Ignores ACTION_UP and long-press repeats (repeatCount > 0).
     */
    public synchronized TriggerEvent.EventType evaluateKeyEvent(
            int action,
            int keyCode,
            int repeatCount,
            long nowMs
    ) {
        if (action != KeyEvent.ACTION_DOWN || repeatCount > 0) {
            return null;
        }

        TriggerEvent.EventType candidate;
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            candidate = TriggerEvent.EventType.VOLUME_UP;
        } else if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            candidate = TriggerEvent.EventType.VOLUME_DOWN;
        } else {
            return null;
        }

        if (!shouldAcceptEvent(candidate, nowMs)) {
            return null;
        }
        return candidate;
    }

    public synchronized void reset() {
        previousVolume = -1;
        manualSuppressed = false;
        suppressionUntilMs = 0L;
        restoreEchoGraceUntilMs = 0L;
        expectedTargetVolume = -1;
        suppressionReason = SuppressionReason.NONE;
        lastAcceptedType = null;
        lastAcceptedTimeMs = Long.MIN_VALUE / 4;
    }
}
