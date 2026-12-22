package com.example.trigger_timer.manager;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.List;

/**
 * Maintains a low-power silent AudioTrack (MODE_STATIC looping silence) ONLY when no other
 * media/game app is playing, so Android continues routing hardware/Bluetooth volume events
 * to STREAM_MUSIC even during silence or screen-off.
 *
 * Deliberately NEVER requests AudioFocus so third-party music apps (Spotify, YouTube Music, etc.)
 * are never paused, ducked, or interrupted.
 */
public class SilentAudioKeepAlive {
    private static final String TAG = "SilentAudioKeepAlive";
    private static final int SAMPLE_RATE_HZ = 8000;
    private static final int FRAME_COUNT = SAMPLE_RATE_HZ; // 1 second static silence loop
    private static final int BUFFER_SIZE_BYTES = FRAME_COUNT * 2; // 16-bit mono PCM

    private final Context appContext;
    private final AudioManager audioManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private AudioTrack silentTrack;
    private AudioManager.AudioPlaybackCallback playbackCallback;
    private boolean isStarted = false;
    private boolean isTrackPlaying = false;

    public SilentAudioKeepAlive(Context context) {
        this.appContext = context.getApplicationContext();
        this.audioManager = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
    }

    public synchronized void start() {
        SettingsManager settings = SettingsManager.getInstance(appContext);
        if (!settings.isTriggerMasterEnabled() || !settings.isSilentKeepAliveEnabled()) {
            stop();
            return;
        }
        if (audioManager == null) {
            return;
        }
        if (isStarted) {
            evaluateAndSyncTrack(audioManager.getActivePlaybackConfigurations());
            return;
        }
        isStarted = true;

        playbackCallback = new AudioManager.AudioPlaybackCallback() {
            @Override
            public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) {
                synchronized (SilentAudioKeepAlive.this) {
                    if (!isStarted) {
                        return;
                    }
                    evaluateAndSyncTrack(configs);
                }
            }
        };

        try {
            audioManager.registerAudioPlaybackCallback(playbackCallback, mainHandler);
            evaluateAndSyncTrack(audioManager.getActivePlaybackConfigurations());
            Log.d(TAG, "SilentAudioKeepAlive started");
        } catch (Exception e) {
            Log.e(TAG, "Failed to start SilentAudioKeepAlive", e);
            stop();
        }
    }

    public synchronized void stop() {
        isStarted = false;
        if (audioManager != null && playbackCallback != null) {
            try {
                audioManager.unregisterAudioPlaybackCallback(playbackCallback);
            } catch (Exception e) {
                Log.e(TAG, "Error unregistering AudioPlaybackCallback", e);
            }
            playbackCallback = null;
        }
        releaseTrackLocked();
        Log.d(TAG, "SilentAudioKeepAlive stopped");
    }

    public synchronized boolean isTrackPlaying() {
        return isTrackPlaying;
    }

    /**
     * Public-SDK safe detection of external media/game playback without hidden APIs.
     * When our own silent track is playing, it accounts for 1 USAGE_MEDIA + CONTENT_TYPE_MUSIC entry.
     */
    private void evaluateAndSyncTrack(List<AudioPlaybackConfiguration> configs) {
        SettingsManager settings = SettingsManager.getInstance(appContext);
        if (!isStarted || !settings.isTriggerMasterEnabled() || !settings.isSilentKeepAliveEnabled()) {
            releaseTrackLocked();
            return;
        }

        int mediaMusicCount = 0;
        int otherMediaOrGameCount = 0;

        if (configs != null) {
            for (AudioPlaybackConfiguration config : configs) {
                if (config == null) continue;
                AudioAttributes attrs = config.getAudioAttributes();
                if (attrs == null) continue;
                int usage = attrs.getUsage();
                if (usage == AudioAttributes.USAGE_MEDIA) {
                    if (attrs.getContentType() == AudioAttributes.CONTENT_TYPE_MUSIC) {
                        mediaMusicCount++;
                    } else {
                        otherMediaOrGameCount++;
                    }
                } else if (usage == AudioAttributes.USAGE_GAME) {
                    otherMediaOrGameCount++;
                }
            }
        }

        boolean otherAppPlaying;
        if (isTrackPlaying) {
            // Subtract our own 1 USAGE_MEDIA + CONTENT_TYPE_MUSIC entry
            otherAppPlaying = otherMediaOrGameCount > 0 || mediaMusicCount > 1;
        } else {
            otherAppPlaying = otherMediaOrGameCount > 0
                    || mediaMusicCount > 0
                    || (audioManager != null && audioManager.isMusicActive());
        }

        if (otherAppPlaying) {
            if (isTrackPlaying) {
                Log.d(TAG, "External media/game playback detected; pausing silent keep-alive");
                releaseTrackLocked();
            }
        } else {
            if (!isTrackPlaying) {
                startTrackLocked();
            }
        }
    }

    private void startTrackLocked() {
        releaseTrackLocked();
        try {
            AudioAttributes attributes = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build();

            AudioFormat format = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE_HZ)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build();

            AudioTrack track = new AudioTrack.Builder()
                    .setAudioAttributes(attributes)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(BUFFER_SIZE_BYTES)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build();

            byte[] silence = new byte[BUFFER_SIZE_BYTES];
            int written = track.write(silence, 0, silence.length);
            if (written <= 0) {
                track.release();
                return;
            }
            track.setLoopPoints(0, FRAME_COUNT, -1);
            track.setVolume(0.0f);
            track.play();

            silentTrack = track;
            isTrackPlaying = true;
            Log.d(TAG, "Silent keep-alive AudioTrack started (8kHz mono MODE_STATIC)");
        } catch (Exception e) {
            Log.e(TAG, "Failed to start silent AudioTrack", e);
            releaseTrackLocked();
        }
    }

    private void releaseTrackLocked() {
        isTrackPlaying = false;
        if (silentTrack != null) {
            try {
                if (silentTrack.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) {
                    silentTrack.stop();
                }
            } catch (Exception ignored) {
            }
            try {
                silentTrack.release();
            } catch (Exception ignored) {
            }
            silentTrack = null;
        }
    }
}
