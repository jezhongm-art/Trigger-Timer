package com.example.trigger_timer.manager;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.util.Log;
import android.view.KeyEvent;

import androidx.media.VolumeProviderCompat;

import com.example.trigger_timer.model.TriggerEvent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class TriggerManager {
    private static final String TAG = "TriggerManager";
    private static final String MEDIA_SESSION_TAG = "TriggerTimerMediaSession";
    private static final int MAX_LOG_SIZE = 50;
    private static final long DEBOUNCE_INTERVAL_MS = 200L;

    public interface TriggerListener {
        void onTriggerEvent(TriggerEvent event);
    }

    private static TriggerManager instance;
    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<TriggerListener> listeners = new CopyOnWriteArrayList<>();

    private final List<TriggerEvent> eventHistory = Collections.synchronizedList(new ArrayList<>());
    private final AtomicInteger volumeUpCount = new AtomicInteger(0);
    private final AtomicInteger volumeDownCount = new AtomicInteger(0);
    private volatile TriggerEvent lastEvent = null;

    private MediaSessionCompat mediaSession;
    private AudioManager audioManager;
    private VolumeObserver volumeObserver;
    private VolumeChangeReceiver volumeReceiver;
    private android.media.AudioTrack silentAudioTrack;
    private Object audioFocusRequest;
    private int previousVolume = -1;
    private long lastEventTime = 0;

    private boolean isObserving = false;
    private final AtomicBoolean isSuppressed = new AtomicBoolean(false);

    private TriggerManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.audioManager = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
        if (audioManager != null) {
            previousVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
        }
    }

    public static synchronized TriggerManager getInstance(Context context) {
        if (instance == null) {
            instance = new TriggerManager(context);
        }
        return instance;
    }

    public void addListener(TriggerListener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(TriggerListener listener) {
        listeners.remove(listener);
    }

    /**
     * Controls whether system volume changes are ignored (e.g. during app's audio ducking/restoring, anchor reset, or volume lock restore).
     */
    public void suppressSystemVolumeChanges(boolean suppress) {
        isSuppressed.set(suppress);
        Log.d(TAG, "suppressSystemVolumeChanges: " + suppress);
        if (!suppress && audioManager != null) {
            previousVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
        }
    }

    /**
     * Called when the user manually toggles the master trigger switch in UI.
     * - OFF -> ON: Forcefully reads current STREAM_MUSIC volume from AudioManager, saves it as new fixed baseline, and starts monitoring.
     * - ON -> OFF: Stops monitoring and releases audio controls without changing volume.
     */
    public synchronized void onUserToggleMasterTrigger(boolean isEnabled) {
        SettingsManager settings = SettingsManager.getInstance(appContext);
        settings.setTriggerMasterEnabled(isEnabled);

        if (isEnabled) {
            if (audioManager == null) {
                audioManager = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
            }
            if (audioManager != null) {
                int currentVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                int maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                int percent = (maxVol > 0) ? Math.round((currentVol * 100f) / maxVol) : 50;

                settings.setFixedVolumeIndex(currentVol);
                settings.setFixedVolumePercent(percent);
                previousVolume = currentVol;
                Log.i(TAG, "User toggled ON. Saved NEW fixed volume baseline: " + currentVol + "/" + maxVol + " (" + percent + "%)");
            }

            // Suppress briefly during startup to avoid self-trigger loops
            suppressSystemVolumeChanges(true);
            startMonitoring();
            mainHandler.postDelayed(() -> suppressSystemVolumeChanges(false), 200);
        } else {
            Log.i(TAG, "User toggled OFF. Stopping monitoring.");
            stopMonitoring();
        }
    }

    /**
     * Backward-compatible alias for onUserToggleMasterTrigger.
     */
    public synchronized void syncMasterTriggerState(boolean isEnabled) {
        onUserToggleMasterTrigger(isEnabled);
    }

    /**
     * Captures current media volume index & percentage and persists it as fixed baseline.
     */
    public synchronized void captureAndSaveFixedVolume() {
        if (audioManager == null) {
            audioManager = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
        }
        if (audioManager != null) {
            int currentVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            int maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int percent = (maxVol > 0) ? Math.round((currentVol * 100f) / maxVol) : 50;

            SettingsManager settings = SettingsManager.getInstance(appContext);
            settings.setFixedVolumeIndex(currentVol);
            settings.setFixedVolumePercent(percent);
            previousVolume = currentVol;
            Log.d(TAG, "Captured fixed volume baseline: " + currentVol + "/" + maxVol + " (" + percent + "%)");
        }
    }

    /**
     * Start monitoring volume and earphone trigger events.
     * When starting from app launch/resume, preserves previously saved fixed baseline.
     */
    public synchronized void startMonitoring() {
        SettingsManager settings = SettingsManager.getInstance(appContext);
        if (!settings.isTriggerMasterEnabled()) {
            Log.d(TAG, "Master trigger is OFF. Skipping startMonitoring.");
            return;
        }

        // If no baseline was ever saved, initialize once with current volume
        if (settings.getFixedVolumeIndex() < 0) {
            captureAndSaveFixedVolume();
        }

        if (isObserving) {
            return;
        }
        isObserving = true;
        Log.d(TAG, "Starting TriggerManager monitoring...");

        requestAudioFocus();
        startSilentAudioTrack();
        setupMediaSession();
        setupContentObserver();
        setupBroadcastReceiver();

        // Initial volume check and anchor setup
        ensureVolumeAnchor();
    }

    /**
     * Stop monitoring volume events and completely release audio resources.
     */
    public synchronized void stopMonitoring() {
        if (!isObserving) {
            return;
        }
        isObserving = false;
        Log.d(TAG, "Stopping TriggerManager monitoring...");

        releaseMediaSession();
        stopSilentAudioTrack();
        abandonAudioFocus();
        releaseContentObserver();
        releaseBroadcastReceiver();
    }

    /**
     * Restores media volume back to the fixed baseline volume with loop prevention.
     */
    public void restoreFixedVolume() {
        SettingsManager settings = SettingsManager.getInstance(appContext);
        if (!settings.isTriggerMasterEnabled()) {
            return;
        }

        int targetVol = settings.getFixedVolumeIndex();
        if (targetVol < 0 || audioManager == null) {
            return;
        }

        int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        // If fixed volume is at MAX (e.g. 15), anchor to (max - 1) so next UP event can be detected
        if (targetVol >= max && max > 1) {
            targetVol = max - 1;
        } else if (targetVol == 0 && max > 1) {
            targetVol = 1;
        }

        final int finalTarget = targetVol;
        mainHandler.postDelayed(() -> {
            try {
                int current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                if (current != finalTarget) {
                    Log.d(TAG, "Restoring fixed volume from " + current + " to " + finalTarget);
                    suppressSystemVolumeChanges(true);
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, finalTarget, 0);
                    previousVolume = finalTarget;
                    mainHandler.postDelayed(() -> suppressSystemVolumeChanges(false), 250);
                }
            } catch (Exception e) {
                Log.e(TAG, "Error restoring fixed volume", e);
                suppressSystemVolumeChanges(false);
            }
        }, 100);
    }

    /**
     * Smart Volume Anchor:
     * If volume is at absolute max (e.g. 15/15), anchor it slightly down (14/15) so the next
     * EarFun Bluetooth Volume UP action can produce a physical 14->15 volume change event.
     */
    public synchronized void ensureVolumeAnchor() {
        if (audioManager == null) return;
        try {
            int current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            if (current >= max && max > 1) {
                Log.d(TAG, "Initial volume is MAX (" + current + "/" + max + "). Anchoring to " + (max - 1) + " for UP detection.");
                suppressSystemVolumeChanges(true);
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, max - 1, 0);
                previousVolume = max - 1;
                mainHandler.postDelayed(() -> suppressSystemVolumeChanges(false), 300);
            } else {
                previousVolume = current;
            }
        } catch (Exception e) {
            Log.e(TAG, "Error ensuring volume anchor", e);
        }
    }

    /**
     * Request AudioFocus so Android routes Bluetooth/AVRCP volume and media controls to our MediaSession.
     */
    private void requestAudioFocus() {
        if (audioManager == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                android.media.AudioAttributes playbackAttributes = new android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build();
                android.media.AudioFocusRequest afr = new android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(playbackAttributes)
                        .setAcceptsDelayedFocusGain(true)
                        .setOnAudioFocusChangeListener(focusChange -> Log.d(TAG, "AudioFocus change: " + focusChange))
                        .build();
                audioFocusRequest = afr;
                int res = audioManager.requestAudioFocus(afr);
                Log.d(TAG, "AudioFocus requested (API 26+), result: " + res);
            } else {
                int res = audioManager.requestAudioFocus(
                        focusChange -> Log.d(TAG, "AudioFocus change: " + focusChange),
                        AudioManager.STREAM_MUSIC,
                        AudioManager.AUDIOFOCUS_GAIN
                );
                Log.d(TAG, "AudioFocus requested (legacy), result: " + res);
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to request AudioFocus", e);
        }
    }

    private void abandonAudioFocus() {
        if (audioManager == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && audioFocusRequest instanceof android.media.AudioFocusRequest) {
                audioManager.abandonAudioFocusRequest((android.media.AudioFocusRequest) audioFocusRequest);
                audioFocusRequest = null;
            } else {
                audioManager.abandonAudioFocus(focusChange -> {});
            }
            Log.d(TAG, "AudioFocus abandoned");
        } catch (Exception e) {
            Log.e(TAG, "Failed to abandon AudioFocus", e);
        }
    }

    private void startSilentAudioTrack() {
        try {
            if (silentAudioTrack == null) {
                int sampleRate = 44100;
                int bufferSize = android.media.AudioTrack.getMinBufferSize(
                        sampleRate,
                        android.media.AudioFormat.CHANNEL_OUT_MONO,
                        android.media.AudioFormat.ENCODING_PCM_16BIT
                );
                if (bufferSize <= 0) bufferSize = 4096;

                byte[] silentData = new byte[bufferSize];

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    silentAudioTrack = new android.media.AudioTrack.Builder()
                            .setAudioAttributes(new android.media.AudioAttributes.Builder()
                                     .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                                    .build())
                            .setAudioFormat(new android.media.AudioFormat.Builder()
                                    .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                                    .setSampleRate(sampleRate)
                                    .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                                    .build())
                            .setBufferSizeInBytes(bufferSize)
                            .setTransferMode(android.media.AudioTrack.MODE_STATIC)
                            .build();
                } else {
                    silentAudioTrack = new android.media.AudioTrack(
                            AudioManager.STREAM_MUSIC,
                            sampleRate,
                            android.media.AudioFormat.CHANNEL_OUT_MONO,
                            android.media.AudioFormat.ENCODING_PCM_16BIT,
                            bufferSize,
                            android.media.AudioTrack.MODE_STATIC
                    );
                }

                silentAudioTrack.write(silentData, 0, silentData.length);
                silentAudioTrack.setLoopPoints(0, silentData.length / 2, -1);
                silentAudioTrack.play();
                Log.d(TAG, "Silent AudioTrack started successfully");
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to start silent AudioTrack", e);
        }
    }

    private void stopSilentAudioTrack() {
        try {
            if (silentAudioTrack != null) {
                silentAudioTrack.stop();
                silentAudioTrack.release();
                silentAudioTrack = null;
                Log.d(TAG, "Silent AudioTrack stopped");
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to stop silent AudioTrack", e);
        }
    }

    private void setupMediaSession() {
        try {
            if (mediaSession != null) {
                return;
            }

            mediaSession = new MediaSessionCompat(appContext, MEDIA_SESSION_TAG);
            mediaSession.setFlags(
                    MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS |
                    MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS
            );

            PlaybackStateCompat state = new PlaybackStateCompat.Builder()
                    .setActions(
                            PlaybackStateCompat.ACTION_PLAY |
                            PlaybackStateCompat.ACTION_PAUSE |
                            PlaybackStateCompat.ACTION_PLAY_PAUSE |
                            PlaybackStateCompat.ACTION_STOP |
                            PlaybackStateCompat.ACTION_SKIP_TO_NEXT |
                            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
                    )
                    .setState(PlaybackStateCompat.STATE_PLAYING, 0, 1.0f)
                    .build();
            mediaSession.setPlaybackState(state);

            mediaSession.setCallback(new MediaSessionCompat.Callback() {
                @Override
                public boolean onMediaButtonEvent(Intent mediaButtonEvent) {
                    if (mediaButtonEvent != null) {
                        KeyEvent event = mediaButtonEvent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                        if (event != null && event.getAction() == KeyEvent.ACTION_DOWN) {
                            Log.d(TAG, "Media button event received: " + event.getKeyCode());
                            return handleKeyEvent(event);
                        }
                    }
                    return super.onMediaButtonEvent(mediaButtonEvent);
                }
            });

            // Route audio controls to local STREAM_MUSIC so Android native volume pipeline is completely preserved
            mediaSession.setPlaybackToLocal(AudioManager.STREAM_MUSIC);
            mediaSession.setActive(true);
            Log.d(TAG, "MediaSessionCompat initialized with local STREAM_MUSIC playback and active");
        } catch (Exception e) {
            Log.e(TAG, "Error initializing MediaSessionCompat", e);
        }
    }

    private void releaseMediaSession() {
        try {
            if (mediaSession != null) {
                mediaSession.setActive(false);
                mediaSession.release();
                mediaSession = null;
                Log.d(TAG, "MediaSessionCompat released");
            }
        } catch (Exception e) {
            Log.e(TAG, "Error releasing MediaSessionCompat", e);
        }
    }

    private void setupContentObserver() {
        if (volumeObserver == null) {
            volumeObserver = new VolumeObserver(mainHandler);
            appContext.getContentResolver().registerContentObserver(
                    Settings.System.CONTENT_URI,
                    true,
                    volumeObserver
            );
            Log.d(TAG, "Volume ContentObserver registered");
        }
    }

    private void releaseContentObserver() {
        if (volumeObserver != null) {
            try {
                appContext.getContentResolver().unregisterContentObserver(volumeObserver);
                volumeObserver = null;
                Log.d(TAG, "Volume ContentObserver unregistered");
            } catch (Exception e) {
                Log.e(TAG, "Error unregistering ContentObserver", e);
            }
        }
    }

    private void setupBroadcastReceiver() {
        if (volumeReceiver == null) {
            volumeReceiver = new VolumeChangeReceiver();
            IntentFilter filter = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
            appContext.registerReceiver(volumeReceiver, filter);
            Log.d(TAG, "VolumeChangeReceiver registered");
        }
    }

    private void releaseBroadcastReceiver() {
        if (volumeReceiver != null) {
            try {
                appContext.unregisterReceiver(volumeReceiver);
                volumeReceiver = null;
                Log.d(TAG, "VolumeChangeReceiver unregistered");
            } catch (Exception e) {
                Log.e(TAG, "Error unregistering BroadcastReceiver", e);
            }
        }
    }

    /**
     * Handles direct KeyEvent when Activity is active.
     */
    public boolean handleKeyEvent(KeyEvent event) {
        if (event == null || event.getAction() != KeyEvent.ACTION_DOWN) {
            return false;
        }

        SettingsManager settings = SettingsManager.getInstance(appContext);
        if (!settings.isTriggerMasterEnabled()) {
            return false; // Allow system to handle volume freely
        }

        int keyCode = event.getKeyCode();
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            Log.d(TAG, "Direct KeyEvent VOLUME_UP captured");
            dispatchEvent(new TriggerEvent(
                    TriggerEvent.EventType.VOLUME_UP,
                    TriggerEvent.SourceType.KEY_EVENT,
                    "KeyCode=" + keyCode + " Repeat=" + event.getRepeatCount()
            ));
            return true;
        } else if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            Log.d(TAG, "Direct KeyEvent VOLUME_DOWN captured");
            dispatchEvent(new TriggerEvent(
                    TriggerEvent.EventType.VOLUME_DOWN,
                    TriggerEvent.SourceType.KEY_EVENT,
                    "KeyCode=" + keyCode + " Repeat=" + event.getRepeatCount()
            ));
            return true;
        }
        return false;
    }

    /**
     * Handles volume changes detected from ContentObserver or BroadcastReceiver.
     */
    private synchronized void processVolumeChange(int currentVolume, TriggerEvent.SourceType sourceType) {
        if (isSuppressed.get()) {
            Log.d(TAG, "Volume change ignored (suppressed): " + currentVolume);
            previousVolume = currentVolume;
            return;
        }

        SettingsManager settings = SettingsManager.getInstance(appContext);
        if (!settings.isTriggerMasterEnabled()) {
            previousVolume = currentVolume;
            return;
        }

        if (previousVolume < 0) {
            previousVolume = currentVolume;
            return;
        }

        int delta = currentVolume - previousVolume;
        int max = audioManager != null ? audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) : 15;
        Log.d(TAG, "processVolumeChange: prev=" + previousVolume + ", cur=" + currentVolume + ", delta=" + delta + ", max=" + max);

        if (delta > 0) {
            dispatchEvent(new TriggerEvent(
                    TriggerEvent.EventType.VOLUME_UP,
                    sourceType,
                    "vol=" + currentVolume + " (+" + delta + ")"
            ));
        } else if (delta < 0) {
            dispatchEvent(new TriggerEvent(
                    TriggerEvent.EventType.VOLUME_DOWN,
                    sourceType,
                    "vol=" + currentVolume + " (" + delta + ")"
            ));
        }

        previousVolume = currentVolume;
    }

    /**
     * Centralized event dispatcher with debouncing, timer/recipe actions and automatic volume lock restoration.
     */
    public void dispatchEvent(TriggerEvent event) {
        if (event == null) return;

        SettingsManager settings = SettingsManager.getInstance(appContext);
        if (!settings.isTriggerMasterEnabled()) {
            return;
        }

        long now = System.currentTimeMillis();
        if (lastEvent != null &&
            lastEvent.getEventType() == event.getEventType() &&
            (now - lastEventTime) < DEBOUNCE_INTERVAL_MS) {
            Log.d(TAG, "Debounced event: " + event);
            return;
        }

        lastEventTime = now;
        lastEvent = event;

        if (event.getEventType() == TriggerEvent.EventType.VOLUME_UP) {
            volumeUpCount.incrementAndGet();
        } else if (event.getEventType() == TriggerEvent.EventType.VOLUME_DOWN) {
            volumeDownCount.incrementAndGet();
        }

        synchronized (eventHistory) {
            eventHistory.add(0, event);
            if (eventHistory.size() > MAX_LOG_SIZE) {
                eventHistory.remove(eventHistory.size() - 1);
            }
        }

        Log.i(TAG, "Trigger event processed: " + event);

        // Execute Timer actions if enabled in settings
        RecipeExecutionManager recipeExecutionManager = RecipeExecutionManager.getInstance(appContext);
        TimerManager timerManager = TimerManager.getInstance(appContext);

        if (event.getEventType() == TriggerEvent.EventType.VOLUME_UP && settings.isVolumeUpTriggerEnabled()) {
            if (recipeExecutionManager.isRecipeActive()) {
                recipeExecutionManager.handleVolumeUpTrigger();
            } else {
                timerManager.start();
            }
        } else if (event.getEventType() == TriggerEvent.EventType.VOLUME_DOWN && settings.isVolumeDownTriggerEnabled()) {
            if (recipeExecutionManager.isRecipeActive()) {
                recipeExecutionManager.handleVolumeDownTrigger();
            } else {
                timerManager.stop();
            }
        }

        // Restore media volume back to the fixed baseline
        restoreFixedVolume();

        mainHandler.post(() -> {
            for (TriggerListener l : listeners) {
                l.onTriggerEvent(event);
            }
        });
    }

    public TriggerEvent getLastEvent() {
        return lastEvent;
    }

    public int getVolumeUpCount() {
        return volumeUpCount.get();
    }

    public int getVolumeDownCount() {
        return volumeDownCount.get();
    }

    public int getTotalCount() {
        return volumeUpCount.get() + volumeDownCount.get();
    }

    public List<TriggerEvent> getEventHistory() {
        synchronized (eventHistory) {
            return new ArrayList<>(eventHistory);
        }
    }

    public void clearHistory() {
        eventHistory.clear();
        volumeUpCount.set(0);
        volumeDownCount.set(0);
        lastEvent = null;
    }

    private class VolumeObserver extends ContentObserver {
        VolumeObserver(Handler handler) {
            super(handler);
        }

        @Override
        public void onChange(boolean selfChange) {
            super.onChange(selfChange);
            if (audioManager == null) return;
            int currentVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            processVolumeChange(currentVolume, TriggerEvent.SourceType.CONTENT_OBSERVER_VOLUME);
        }
    }

    private class VolumeChangeReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            if ("android.media.VOLUME_CHANGED_ACTION".equals(intent.getAction())) {
                int streamType = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1);
                if (streamType == AudioManager.STREAM_MUSIC || streamType == AudioManager.USE_DEFAULT_STREAM_TYPE) {
                    int volume = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1);
                    if (volume >= 0) {
                        processVolumeChange(volume, TriggerEvent.SourceType.BROADCAST_RECEIVER);
                    }
                }
            }
        }
    }
}
