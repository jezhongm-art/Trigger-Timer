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
     * Controls whether system volume changes are ignored (e.g. during app's audio ducking/restoring or anchor reset).
     */
    public void suppressSystemVolumeChanges(boolean suppress) {
        isSuppressed.set(suppress);
        Log.d(TAG, "suppressSystemVolumeChanges: " + suppress);
        if (!suppress && audioManager != null) {
            previousVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
        }
    }

    /**
     * Start monitoring volume and earphone trigger events.
     */
    public synchronized void startMonitoring() {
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

        // Initial volume check and smart anchor setup
        ensureVolumeAnchor();
    }

    /**
     * Stop monitoring volume events.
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
     * Smart Volume Anchor:
     * If volume is at absolute max (e.g. 15/15), anchor it slightly down (14/15) so the next
     * EarFun Bluetooth Volume UP action can produce a physical 14->15 volume change event.
     */
    private void ensureVolumeAnchor() {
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
        if (silentAudioTrack != null) {
            try {
                silentAudioTrack.stop();
                silentAudioTrack.release();
            } catch (Exception e) {
                Log.e(TAG, "Error stopping silent AudioTrack", e);
            }
            silentAudioTrack = null;
        }
    }

    private void setupMediaSession() {
        try {
            if (mediaSession == null) {
                mediaSession = new MediaSessionCompat(appContext, MEDIA_SESSION_TAG);
                mediaSession.setFlags(
                        MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS |
                        MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS
                );

                PlaybackStateCompat state = new PlaybackStateCompat.Builder()
                        .setActions(PlaybackStateCompat.ACTION_PLAY |
                                    PlaybackStateCompat.ACTION_PAUSE |
                                    PlaybackStateCompat.ACTION_PLAY_PAUSE |
                                    PlaybackStateCompat.ACTION_STOP |
                                    PlaybackStateCompat.ACTION_SKIP_TO_NEXT |
                                    PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS)
                        .setState(PlaybackStateCompat.STATE_PLAYING, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 1.0f)
                        .build();
                mediaSession.setPlaybackState(state);

                VolumeProviderCompat volumeProvider = new VolumeProviderCompat(
                        VolumeProviderCompat.VOLUME_CONTROL_RELATIVE,
                        100,
                        50
                ) {
                    @Override
                    public void onAdjustVolume(int direction) {
                        Log.d(TAG, "MediaSession onAdjustVolume received: direction=" + direction);
                        if (direction > 0) {
                            dispatchEvent(new TriggerEvent(
                                    TriggerEvent.EventType.VOLUME_UP,
                                    TriggerEvent.SourceType.MEDIA_SESSION_VOLUME_PROVIDER,
                                    "direction=" + direction + " (VolumeProvider)"
                            ));
                        } else if (direction < 0) {
                            dispatchEvent(new TriggerEvent(
                                    TriggerEvent.EventType.VOLUME_DOWN,
                                    TriggerEvent.SourceType.MEDIA_SESSION_VOLUME_PROVIDER,
                                    "direction=" + direction + " (VolumeProvider)"
                            ));
                        }
                        setCurrentVolume(50);
                    }
                };

                mediaSession.setPlaybackToRemote(volumeProvider);

                mediaSession.setCallback(new MediaSessionCompat.Callback() {
                    @Override
                    public boolean onMediaButtonEvent(Intent mediaButtonIntent) {
                        if (mediaButtonIntent != null && Intent.ACTION_MEDIA_BUTTON.equals(mediaButtonIntent.getAction())) {
                            KeyEvent keyEvent = mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                            if (keyEvent != null && keyEvent.getAction() == KeyEvent.ACTION_DOWN) {
                                int keyCode = keyEvent.getKeyCode();
                                Log.d(TAG, "MediaSession onMediaButtonEvent: keyCode=" + keyCode);
                                if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                                    dispatchEvent(new TriggerEvent(
                                            TriggerEvent.EventType.VOLUME_UP,
                                            TriggerEvent.SourceType.KEY_EVENT,
                                            "MediaButton VOLUME_UP"
                                    ));
                                    return true;
                                } else if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                                    dispatchEvent(new TriggerEvent(
                                            TriggerEvent.EventType.VOLUME_DOWN,
                                            TriggerEvent.SourceType.KEY_EVENT,
                                            "MediaButton VOLUME_DOWN"
                                    ));
                                    return true;
                                }
                            }
                        }
                        return super.onMediaButtonEvent(mediaButtonIntent);
                    }
                });

                mediaSession.setActive(true);
                Log.d(TAG, "MediaSession initialized and active");
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to setup MediaSession", e);
        }
    }

    private void releaseMediaSession() {
        if (mediaSession != null) {
            try {
                mediaSession.setActive(false);
                mediaSession.release();
            } catch (Exception e) {
                Log.e(TAG, "Error releasing MediaSession", e);
            }
            mediaSession = null;
        }
    }

    private void setupContentObserver() {
        try {
            if (volumeObserver == null) {
                volumeObserver = new VolumeObserver(mainHandler);
                appContext.getContentResolver().registerContentObserver(
                        Settings.System.CONTENT_URI,
                        true,
                        volumeObserver
                );
                if (audioManager != null) {
                    previousVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                }
                Log.d(TAG, "ContentObserver registered (initial volume: " + previousVolume + ")");
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to register ContentObserver", e);
        }
    }

    private void releaseContentObserver() {
        if (volumeObserver != null) {
            try {
                appContext.getContentResolver().unregisterContentObserver(volumeObserver);
            } catch (Exception e) {
                Log.e(TAG, "Error unregistering ContentObserver", e);
            }
            volumeObserver = null;
        }
    }

    private void setupBroadcastReceiver() {
        try {
            if (volumeReceiver == null) {
                volumeReceiver = new VolumeChangeReceiver();
                IntentFilter filter = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
                appContext.registerReceiver(volumeReceiver, filter);
                Log.d(TAG, "VolumeChangeReceiver registered");
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to register VolumeChangeReceiver", e);
        }
    }

    private void releaseBroadcastReceiver() {
        if (volumeReceiver != null) {
            try {
                appContext.unregisterReceiver(volumeReceiver);
            } catch (Exception e) {
                Log.e(TAG, "Error unregistering VolumeChangeReceiver", e);
            }
            volumeReceiver = null;
        }
    }

    /**
     * Direct KeyEvent handler called from Activity dispatchKeyEvent / onKeyDown.
     */
    public boolean handleKeyEvent(KeyEvent event) {
        if (event == null || event.getAction() != KeyEvent.ACTION_DOWN) {
            return false;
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

            // If volume reached MAX, anchor it down to (max - 1) so next UP can be detected again
            if (currentVolume >= max && max > 1) {
                Log.d(TAG, "Volume reached MAX. Anchoring down to " + (max - 1) + " for next UP detection.");
                suppressSystemVolumeChanges(true);
                if (audioManager != null) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, max - 1, 0);
                }
                previousVolume = max - 1;
                mainHandler.postDelayed(() -> suppressSystemVolumeChanges(false), 300);
                return;
            }
        } else if (delta < 0) {
            dispatchEvent(new TriggerEvent(
                    TriggerEvent.EventType.VOLUME_DOWN,
                    sourceType,
                    "vol=" + currentVolume + " (" + delta + ")"
            ));

            // If volume reached MIN (0), anchor it up to 1 so next DOWN can be detected again
            if (currentVolume == 0) {
                Log.d(TAG, "Volume reached MIN. Anchoring up to 1 for next DOWN detection.");
                suppressSystemVolumeChanges(true);
                if (audioManager != null) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 1, 0);
                }
                previousVolume = 1;
                mainHandler.postDelayed(() -> suppressSystemVolumeChanges(false), 300);
                return;
            }
        }

        previousVolume = currentVolume;
    }

    /**
     * Centralized event dispatcher with debouncing and history management.
     */
    public void dispatchEvent(TriggerEvent event) {
        if (event == null) return;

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
        SettingsManager settings = SettingsManager.getInstance(appContext);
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
