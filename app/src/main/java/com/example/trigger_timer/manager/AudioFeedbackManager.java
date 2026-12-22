package com.example.trigger_timer.manager;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.util.Log;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Handles non-destructive AudioFocus ducking and silent-mode-safe completion chimes
 * via AudioTrack (USAGE_MEDIA + CONTENT_TYPE_SONIFICATION) when the timer reaches 00:00.
 */
public class AudioFeedbackManager {
    private static final String TAG = "AudioFeedbackManager";
    private static final int SAMPLE_RATE_HZ = 44100;
    private static final long COMPLETION_FEEDBACK_DURATION_MS = 800L;

    private static AudioFeedbackManager instance;
    private static short[] cachedChimePcm;

    private final Context appContext;
    private final AudioManager audioManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean isPlayingFeedback = new AtomicBoolean(false);

    private AudioTrack activeTrack = null;
    private AudioFocusRequest activeFocusRequest = null;
    private Runnable completionCleanupRunnable = null;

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
     * Synthesizes a calm, clearly audible 2-tone warm bell chime (~720ms):
     * A4 (440Hz, 220ms) -> 60ms gap -> D5 (587.33Hz, 380ms) -> 60ms trailing silence,
     * with soft cosine attack, gentle 2nd harmonic warmth, and natural decay.
     */
    public static synchronized short[] generateCompletionChimePcm() {
        if (cachedChimePcm != null) {
            return cachedChimePcm;
        }
        int tone1Samples = (SAMPLE_RATE_HZ * 220) / 1000;
        int gapSamples = (SAMPLE_RATE_HZ * 60) / 1000;
        int tone2Samples = (SAMPLE_RATE_HZ * 380) / 1000;
        int tailSamples = (SAMPLE_RATE_HZ * 60) / 1000;

        short[] pcm = new short[tone1Samples + gapSamples + tone2Samples + tailSamples];
        double amplitude = Short.MAX_VALUE * 0.90;

        writeWarmToneSegment(pcm, 0, tone1Samples, 440.0, amplitude, 12, 30, 1.8);
        writeWarmToneSegment(pcm, tone1Samples + gapSamples, tone2Samples, 587.33, amplitude, 12, 60, 2.4);

        cachedChimePcm = pcm;
        return pcm;
    }

    private static void writeWarmToneSegment(
            short[] buffer,
            int offset,
            int length,
            double freqHz,
            double amplitude,
            int fadeInMs,
            int fadeOutMs,
            double decayRate
    ) {
        int fadeInSamples = Math.min(length / 2, (SAMPLE_RATE_HZ * fadeInMs) / 1000);
        int fadeOutSamples = Math.min(length / 2, (SAMPLE_RATE_HZ * fadeOutMs) / 1000);
        double w = 2.0 * Math.PI * freqHz / SAMPLE_RATE_HZ;

        for (int i = 0; i < length; i++) {
            double progress = (double) i / length;
            double env = Math.exp(-decayRate * progress);
            if (fadeInSamples > 0 && i < fadeInSamples) {
                env *= 0.5 * (1.0 - Math.cos(Math.PI * i / fadeInSamples));
            }
            if (fadeOutSamples > 0 && i >= length - fadeOutSamples) {
                env *= (double) (length - 1 - i) / fadeOutSamples;
            }
            // Fundamental + soft, faster-decaying 2nd harmonic for warm clarity without harshness
            double harmonic2 = 0.22 * Math.exp(-4.0 * progress) * Math.sin(2.0 * w * i);
            double wave = (Math.sin(w * i) + harmonic2) / 1.22;
            long sample = Math.round(wave * amplitude * Math.max(0.0, env));
            buffer[offset + i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, sample));
        }
    }

    /**
     * Executes completion feedback (vibration + optional AudioFocus-ducked PCM chime) with callback.
     */
    public void playTimerCompletionFeedback(Runnable onComplete) {
        SettingsManager settings = SettingsManager.getInstance(appContext);

        // 1. Vibration feedback (fires even if media volume is 0)
        if (settings.isVibrationEnabled()) {
            triggerVibration();
        }

        // 2. Sound feedback with transient AudioFocus ducking (never mutates OS STREAM_MUSIC volume)
        if (settings.isSoundEnabled()) {
            triggerSoundWithAudioFocusDucking(onComplete);
        } else {
            if (onComplete != null) {
                mainHandler.post(onComplete);
            }
        }
    }

    public void playTimerCompletionFeedback() {
        playTimerCompletionFeedback(null);
    }

    /**
     * Immediately stops any active completion chime, abandons AudioFocus, and cancels pending callbacks.
     */
    public synchronized void cancelFeedback() {
        if (completionCleanupRunnable != null) {
            mainHandler.removeCallbacks(completionCleanupRunnable);
            completionCleanupRunnable = null;
        }
        releaseActiveTrackLocked();
        abandonFocusLocked();
        isPlayingFeedback.set(false);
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

    private synchronized void triggerSoundWithAudioFocusDucking(Runnable onComplete) {
        if (!isPlayingFeedback.compareAndSet(false, true)) {
            Log.w(TAG, "Completion feedback is already playing, skipping duplicate trigger.");
            if (onComplete != null) {
                mainHandler.post(onComplete);
            }
            return;
        }

        try {
            requestTransientDuckFocusLocked();
            playCompletionChimeLocked();

            if (completionCleanupRunnable != null) {
                mainHandler.removeCallbacks(completionCleanupRunnable);
            }

            completionCleanupRunnable = () -> {
                synchronized (AudioFeedbackManager.this) {
                    completionCleanupRunnable = null;
                    releaseActiveTrackLocked();
                    abandonFocusLocked();
                    isPlayingFeedback.set(false);
                }
                if (onComplete != null) {
                    onComplete.run();
                }
            };
            mainHandler.postDelayed(completionCleanupRunnable, COMPLETION_FEEDBACK_DURATION_MS);
        } catch (Exception e) {
            Log.e(TAG, "Error playing completion chime feedback", e);
            releaseActiveTrackLocked();
            abandonFocusLocked();
            isPlayingFeedback.set(false);
            if (onComplete != null) {
                mainHandler.post(onComplete);
            }
        }
    }

    private void requestTransientDuckFocusLocked() {
        if (audioManager == null) {
            return;
        }
        abandonFocusLocked();
        try {
            AudioAttributes focusAttrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build();

            AudioFocusRequest request = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(focusAttrs)
                    .setAcceptsDelayedFocusGain(false)
                    .setOnAudioFocusChangeListener(focusChange -> {
                    })
                    .build();

            audioManager.requestAudioFocus(request);
            activeFocusRequest = request;
        } catch (Exception e) {
            Log.e(TAG, "Failed to request transient duck AudioFocus", e);
        }
    }

    private void abandonFocusLocked() {
        if (audioManager != null && activeFocusRequest != null) {
            try {
                audioManager.abandonAudioFocusRequest(activeFocusRequest);
            } catch (Exception e) {
                Log.e(TAG, "Failed to abandon AudioFocusRequest", e);
            }
            activeFocusRequest = null;
        }
    }

    private void playCompletionChimeLocked() {
        releaseActiveTrackLocked();
        short[] pcm = generateCompletionChimePcm();
        int bufferBytes = pcm.length * 2;

        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();

        AudioFormat format = new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE_HZ)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build();

        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build();

        int written = track.write(pcm, 0, pcm.length);
        if (written <= 0) {
            track.release();
            return;
        }
        track.play();
        activeTrack = track;
    }

    private void releaseActiveTrackLocked() {
        if (activeTrack != null) {
            try {
                if (activeTrack.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) {
                    activeTrack.stop();
                }
            } catch (Exception ignored) {
            }
            try {
                activeTrack.release();
            } catch (Exception ignored) {
            }
            activeTrack = null;
        }
    }
}
