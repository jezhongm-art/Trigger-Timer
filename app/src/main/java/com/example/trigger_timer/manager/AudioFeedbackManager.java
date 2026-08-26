package com.example.trigger_timer.manager;

import android.content.Context;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.util.Log;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Handles audio ducking and completion sound effects when the timer reaches 00:00.
 */
public class AudioFeedbackManager {
    private static final String TAG = "AudioFeedbackManager";
    private static final long COMPLETION_SOUND_DURATION_MS = 1000L; // ~1.0 second
    private static final long VOLUME_RESTORE_SAFETY_MARGIN_MS = 300L;

    private static AudioFeedbackManager instance;
    private final Context appContext;
    private final AudioManager audioManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean isPlayingFeedback = new AtomicBoolean(false);

    private int savedOriginalVolume = -1;
    private Runnable volumeRestoreRunnable = null;

    private AudioFeedbackManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.audioManager = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
    }

    public static synchronized AudioFeedbackManager getInstance(Context context) {
        if (instance == null) {
            instance = new AudioFeedbackManager(context);
        }
        return instance;
    }

    /**
     * Executes the completion feedback with a completion callback.
     */
    public void playTimerCompletionFeedback(Runnable onComplete) {
        SettingsManager settings = SettingsManager.getInstance(appContext);

        // 1. Vibration feedback
        if (settings.isVibrationEnabled()) {
            triggerVibration();
        }

        // 2. Sound feedback with Media Volume Ducking
        if (settings.isSoundEnabled()) {
            triggerSoundWithDucking(onComplete);
        } else {
            if (onComplete != null) {
                mainHandler.post(onComplete);
            }
        }
    }

    public void playTimerCompletionFeedback() {
        playTimerCompletionFeedback(null);
    }

    private void triggerVibration() {
        try {
            Vibrator vibrator;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                VibratorManager vm = (VibratorManager) appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                vibrator = vm != null ? vm.getDefaultVibrator() : null;
            } else {
                vibrator = (Vibrator) appContext.getSystemService(Context.VIBRATOR_SERVICE);
            }

            if (vibrator != null && vibrator.hasVibrator()) {
                long[] pattern = {0, 250, 150, 250, 150, 300};
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1));
                } else {
                    vibrator.vibrate(pattern, -1);
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to execute vibration", e);
        }
    }

    private void triggerSoundWithDucking(Runnable onComplete) {
        // Prevent duplicate concurrent execution
        if (!isPlayingFeedback.compareAndSet(false, true)) {
            Log.w(TAG, "Completion feedback is already playing, skipping duplicate trigger.");
            if (onComplete != null) {
                mainHandler.post(onComplete);
            }
            return;
        }

        TriggerManager triggerManager = TriggerManager.getInstance(appContext);
        SettingsManager settings = SettingsManager.getInstance(appContext);

        try {
            boolean hasMusicVolume = false;
            if (audioManager != null) {
                int currentVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                savedOriginalVolume = currentVol;

                if (currentVol > 0) {
                    hasMusicVolume = true;
                    // Suppress trigger detection so app's volume ducking won't trigger false Volume DOWN
                    triggerManager.suppressSystemVolumeChanges(true);

                    // Duck music volume to ~35% of original (at least 1 so music remains audible)
                    int duckedVol = Math.max(1, (int) Math.round(currentVol * 0.35));
                    Log.d(TAG, "Ducking media volume from " + currentVol + " to " + duckedVol);
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, duckedVol, 0);
                }
            }

            // Play the 1-second distinct completion tone
            playCompletionTone();

            // Schedule restoration of media volume after completion sound finishes (~1.0s)
            final boolean shouldRestoreVolume = hasMusicVolume;
            int targetRestore = savedOriginalVolume;
            if (settings.isTriggerMasterEnabled() && settings.getFixedVolumeIndex() >= 0) {
                targetRestore = settings.getFixedVolumeIndex();
            }

            // Apply Smart Volume Anchor on restoration if target is MAX (e.g. 15/15 -> anchor to 14)
            int maxVol = audioManager != null ? audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) : 15;
            if (targetRestore >= maxVol && maxVol > 1) {
                targetRestore = maxVol - 1;
            } else if (targetRestore == 0 && maxVol > 1) {
                targetRestore = 1;
            }
            final int volumeToRestore = targetRestore;

            if (volumeRestoreRunnable != null) {
                mainHandler.removeCallbacks(volumeRestoreRunnable);
            }

            volumeRestoreRunnable = () -> {
                try {
                    if (shouldRestoreVolume && audioManager != null) {
                        Log.d(TAG, "Restoring media volume back to anchor: " + volumeToRestore);
                        // Ensure volume events are suppressed while restoring so it won't trigger false Volume UP
                        triggerManager.suppressSystemVolumeChanges(true);
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, volumeToRestore, 0);
                    }
                } catch (Exception e) {
                    Log.e(TAG, "Failed to restore media volume", e);
                } finally {
                    savedOriginalVolume = -1;
                    isPlayingFeedback.set(false);
                    volumeRestoreRunnable = null;

                    // Ensure volume anchor is intact and un-suppress trigger detection after safety margin
                    mainHandler.postDelayed(() -> {
                        triggerManager.ensureVolumeAnchor();
                        triggerManager.suppressSystemVolumeChanges(false);
                        if (onComplete != null) {
                            onComplete.run();
                        }
                    }, VOLUME_RESTORE_SAFETY_MARGIN_MS);
                }
            };

            mainHandler.postDelayed(volumeRestoreRunnable, COMPLETION_SOUND_DURATION_MS);

        } catch (Exception e) {
            Log.e(TAG, "Error during sound ducking feedback", e);
            // Restore immediately if exception occurs
            if (savedOriginalVolume >= 0 && audioManager != null) {
                try {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, savedOriginalVolume, 0);
                } catch (Exception ignored) {}
            }
            savedOriginalVolume = -1;
            isPlayingFeedback.set(false);
            triggerManager.suppressSystemVolumeChanges(false);
            if (onComplete != null) {
                mainHandler.post(onComplete);
            }
        }
    }

    /**
     * Plays a high-clarity prompt tone (~1000ms total) using ToneGenerator.
     */
    private void playCompletionTone() {
        try {
            // Using STREAM_NOTIFICATION so tone sounds clearly independent of STREAM_MUSIC ducking
            ToneGenerator toneGen = new ToneGenerator(AudioManager.STREAM_NOTIFICATION, 100);
            toneGen.startTone(ToneGenerator.TONE_PROP_PROMPT, (int) (COMPLETION_SOUND_DURATION_MS - 50));

            // Release ToneGenerator after tone ends
            mainHandler.postDelayed(() -> {
                try {
                    toneGen.release();
                } catch (Exception ignored) {}
            }, COMPLETION_SOUND_DURATION_MS + 200);

        } catch (Exception e) {
            Log.e(TAG, "Failed to play completion tone via ToneGenerator", e);
        }
    }
}
