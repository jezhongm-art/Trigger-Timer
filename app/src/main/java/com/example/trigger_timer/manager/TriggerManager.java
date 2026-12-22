package com.example.trigger_timer.manager;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.util.Log;
import android.view.KeyEvent;

import androidx.core.content.ContextCompat;
import androidx.core.content.IntentCompat;

import com.example.trigger_timer.model.TriggerEvent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

public class TriggerManager {
    private static final String TAG = "TriggerManager";
    private static final String MEDIA_SESSION_TAG = "TriggerTimerMediaSession";
    private static final int MAX_LOG_SIZE = 50;
    private static final long RESTORE_DELAY_MS = 150L;
    private static final long RESTORE_SUPPRESSION_MS = 450L;
    private static final long DEVICE_SWITCH_RESYNC_DELAY_MS = 300L;
    private static final long STARTUP_SUPPRESSION_MS = 300L;

    public static final class AudioOutputInfo {
        private final String deviceTypeLabel;
        private final String productName;
        private final int currentVolume;
        private final int maxVolume;
        private final int minVolume;
        private final boolean externalHeadset;

        public AudioOutputInfo(
                String deviceTypeLabel,
                String productName,
                int currentVolume,
                int maxVolume,
                int minVolume,
                boolean externalHeadset
        ) {
            this.deviceTypeLabel = deviceTypeLabel != null ? deviceTypeLabel : "スピーカー";
            this.productName = productName != null ? productName.trim() : "";
            this.currentVolume = currentVolume;
            this.maxVolume = maxVolume;
            this.minVolume = minVolume;
            this.externalHeadset = externalHeadset;
        }

        public String getDeviceTypeLabel() {
            return deviceTypeLabel;
        }

        public String getProductName() {
            return productName;
        }

        public int getCurrentVolume() {
            return currentVolume;
        }

        public int getMaxVolume() {
            return maxVolume;
        }

        public int getMinVolume() {
            return minVolume;
        }

        public boolean isExternalHeadset() {
            return externalHeadset;
        }

        public String getShortDeviceLabel() {
            if (externalHeadset && !productName.isEmpty()) {
                return deviceTypeLabel + " (" + productName + ")";
            }
            return deviceTypeLabel;
        }

        public String formatDisplay() {
            return String.format(
                    Locale.getDefault(),
                    "出力: %s / 音量 %d/%d",
                    getShortDeviceLabel(),
                    currentVolume,
                    maxVolume
            );
        }
    }

    public interface TriggerListener {
        void onTriggerEvent(TriggerEvent event);

        default void onAudioOutputChanged(AudioOutputInfo info) {
        }
    }

    private static TriggerManager instance;
    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<TriggerListener> listeners = new CopyOnWriteArrayList<>();

    private final List<TriggerEvent> eventHistory = Collections.synchronizedList(new ArrayList<>());
    private final AtomicInteger volumeUpCount = new AtomicInteger(0);
    private final AtomicInteger volumeDownCount = new AtomicInteger(0);
    private volatile TriggerEvent lastEvent = null;

    private final VolumeTriggerEngine engine = new VolumeTriggerEngine();
    private final SilentAudioKeepAlive silentKeepAlive;

    private MediaSessionCompat mediaSession;
    private AudioManager audioManager;
    private VolumeChangeReceiver volumeReceiver;
    private ContentObserver volumeContentObserver;
    private AudioDeviceCallback audioDeviceCallback;

    private Runnable pendingRestoreRunnable = null;
    private Runnable pendingDeviceResyncRunnable = null;
    private boolean isObserving = false;

    private TriggerManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.audioManager = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
        this.silentKeepAlive = new SilentAudioKeepAlive(appContext);
        if (audioManager != null) {
            engine.syncVolume(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC));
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
     * Controls whether system volume changes are ignored (e.g. during anchor reset or volume lock restore).
     */
    public void suppressSystemVolumeChanges(boolean suppress) {
        int currentVol = audioManager != null ? audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) : -1;
        engine.setManualSuppression(suppress, currentVol);
        Log.d(TAG, "suppressSystemVolumeChanges: " + suppress);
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
            captureAndSaveFixedVolume();
            engine.beginSuppression(nowMs(), STARTUP_SUPPRESSION_MS, -1, VolumeTriggerEngine.SuppressionReason.STARTUP);
            startMonitoring();
            notifyAudioOutputChanged();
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
     * Synchronizes SilentAudioKeepAlive when compatibility settings change while monitoring.
     */
    public synchronized void syncKeepAliveState() {
        SettingsManager settings = SettingsManager.getInstance(appContext);
        if (isObserving && settings.isTriggerMasterEnabled() && settings.isSilentKeepAliveEnabled()) {
            silentKeepAlive.start();
        } else {
            silentKeepAlive.stop();
        }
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
            engine.syncVolume(currentVol);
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

        if (settings.getFixedVolumeIndex() < 0) {
            captureAndSaveFixedVolume();
        }

        if (isObserving) {
            syncKeepAliveState();
            return;
        }
        isObserving = true;
        Log.d(TAG, "Starting TriggerManager monitoring...");

        setupMediaSession();
        setupBroadcastReceiver();
        setupContentObserver();
        setupAudioDeviceCallback();
        syncKeepAliveState();

        ensureVolumeAnchor();
        notifyAudioOutputChanged();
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

        if (pendingRestoreRunnable != null) {
            mainHandler.removeCallbacks(pendingRestoreRunnable);
            pendingRestoreRunnable = null;
        }
        if (pendingDeviceResyncRunnable != null) {
            mainHandler.removeCallbacks(pendingDeviceResyncRunnable);
            pendingDeviceResyncRunnable = null;
        }

        silentKeepAlive.stop();
        releaseAudioDeviceCallback();
        releaseContentObserver();
        releaseMediaSession();
        releaseBroadcastReceiver();
    }

    /**
     * Restores media volume back to the fixed baseline volume with loop and echo-back prevention.
     * When fixed-volume lock is disabled, only ensures volume is not pinned at min/max boundaries.
     */
    public void restoreFixedVolume() {
        SettingsManager settings = SettingsManager.getInstance(appContext);
        if (!settings.isTriggerMasterEnabled() || audioManager == null) {
            return;
        }

        if (!settings.isFixedVolumeLockEnabled()) {
            ensureVolumeAnchor();
            return;
        }

        int targetVol = settings.getFixedVolumeIndex();
        if (targetVol < 0) {
            return;
        }

        int min = getStreamMinVolume();
        int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        final int finalTarget = VolumeTriggerEngine.computeSafeAnchor(targetVol, min, max);

        if (pendingRestoreRunnable != null) {
            mainHandler.removeCallbacks(pendingRestoreRunnable);
            pendingRestoreRunnable = null;
        }

        pendingRestoreRunnable = () -> {
            try {
                int current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                if (current != finalTarget) {
                    Log.d(TAG, "Restoring fixed volume from " + current + " to " + finalTarget);
                    engine.beginSuppression(nowMs(), RESTORE_SUPPRESSION_MS, finalTarget);
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, finalTarget, 0);
                    engine.syncVolume(finalTarget);
                }
            } catch (Exception e) {
                Log.e(TAG, "Error restoring fixed volume", e);
            } finally {
                pendingRestoreRunnable = null;
            }
        };
        mainHandler.postDelayed(pendingRestoreRunnable, RESTORE_DELAY_MS);
    }

    /**
     * Smart Volume Anchor:
     * Clamps volume into [min + 1, max - 1] when at min/max boundary so the next
     * earphone Volume UP/DOWN action produces an observable physical volume change.
     */
    public synchronized void ensureVolumeAnchor() {
        if (audioManager == null) return;
        try {
            int current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            int min = getStreamMinVolume();
            int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int safeAnchor = VolumeTriggerEngine.computeSafeAnchor(current, min, max);
            if (safeAnchor != current) {
                Log.d(TAG, "Boundary volume detected (" + current + " in [" + min + "," + max + "]). Anchoring to " + safeAnchor);
                engine.beginSuppression(nowMs(), RESTORE_SUPPRESSION_MS, safeAnchor);
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, safeAnchor, 0);
                engine.syncVolume(safeAnchor);
            } else {
                engine.syncVolume(current);
            }
        } catch (Exception e) {
            Log.e(TAG, "Error ensuring volume anchor", e);
        }
    }

    public int getStreamMinVolume() {
        if (audioManager == null) {
            return 0;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return audioManager.getStreamMinVolume(AudioManager.STREAM_MUSIC);
        }
        return 0;
    }

    public AudioOutputInfo getCurrentAudioOutputInfo() {
        if (audioManager == null) {
            return new AudioOutputInfo("スピーカー", "", 0, 15, 0, false);
        }
        int cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
        int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int min = getStreamMinVolume();

        AudioDeviceInfo[] outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
        AudioDeviceInfo preferred = selectPreferredOutputDevice(outputs);
        if (preferred != null) {
            String typeLabel = getDeviceTypeLabel(preferred.getType());
            CharSequence prod = preferred.getProductName();
            String prodName = prod != null ? prod.toString() : "";
            return new AudioOutputInfo(typeLabel, prodName, cur, max, min, true);
        }
        return new AudioOutputInfo("スピーカー", "", cur, max, min, false);
    }

    private AudioDeviceInfo selectPreferredOutputDevice(AudioDeviceInfo[] devices) {
        if (devices == null) return null;
        AudioDeviceInfo fallback = null;
        for (AudioDeviceInfo d : devices) {
            if (d == null || !d.isSink()) continue;
            int type = d.getType();
            if (isBluetoothOutputType(type)) {
                return d;
            }
            if (isWiredOrUsbOutputType(type) && fallback == null) {
                fallback = d;
            }
        }
        return fallback;
    }

    private boolean isRelevantOutputDevice(AudioDeviceInfo device) {
        if (device == null || !device.isSink()) return false;
        int type = device.getType();
        return isBluetoothOutputType(type) || isWiredOrUsbOutputType(type);
    }

    private boolean isBluetoothOutputType(int type) {
        if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
            return true;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER;
        }
        return false;
    }

    private boolean isWiredOrUsbOutputType(int type) {
        return type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                || type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                || type == AudioDeviceInfo.TYPE_USB_HEADSET
                || type == AudioDeviceInfo.TYPE_USB_DEVICE;
    }

    private String getDeviceTypeLabel(int type) {
        if (isBluetoothOutputType(type)) {
            return "Bluetooth";
        }
        if (type == AudioDeviceInfo.TYPE_USB_HEADSET || type == AudioDeviceInfo.TYPE_USB_DEVICE) {
            return "USBオーディオ";
        }
        if (type == AudioDeviceInfo.TYPE_WIRED_HEADSET || type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES) {
            return "有線イヤホン";
        }
        return "スピーカー";
    }

    private void setupAudioDeviceCallback() {
        if (audioManager == null || audioDeviceCallback != null) {
            return;
        }
        audioDeviceCallback = new AudioDeviceCallback() {
            @Override
            public void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) {
                if (hasRelevantOutputDevice(addedDevices)) {
                    handleAudioDeviceChanged("added");
                }
            }

            @Override
            public void onAudioDevicesRemoved(AudioDeviceInfo[] removedDevices) {
                if (hasRelevantOutputDevice(removedDevices)) {
                    handleAudioDeviceChanged("removed");
                }
            }
        };
        try {
            audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler);
            Log.d(TAG, "AudioDeviceCallback registered");
        } catch (Exception e) {
            Log.e(TAG, "Error registering AudioDeviceCallback", e);
            audioDeviceCallback = null;
        }
    }

    private void releaseAudioDeviceCallback() {
        if (audioManager != null && audioDeviceCallback != null) {
            try {
                audioManager.unregisterAudioDeviceCallback(audioDeviceCallback);
            } catch (Exception e) {
                Log.e(TAG, "Error unregistering AudioDeviceCallback", e);
            }
            audioDeviceCallback = null;
        }
    }

    private boolean hasRelevantOutputDevice(AudioDeviceInfo[] devices) {
        if (devices == null) return false;
        for (AudioDeviceInfo d : devices) {
            if (isRelevantOutputDevice(d)) {
                return true;
            }
        }
        return false;
    }

    private void handleAudioDeviceChanged(String reason) {
        Log.i(TAG, "Audio output device " + reason + "; suppressing volume jump for "
                + VolumeTriggerEngine.DEFAULT_DEVICE_SWITCH_SUPPRESSION_MS + "ms");
        engine.beginDeviceSwitchSuppression(nowMs(), VolumeTriggerEngine.DEFAULT_DEVICE_SWITCH_SUPPRESSION_MS);

        if (pendingRestoreRunnable != null) {
            mainHandler.removeCallbacks(pendingRestoreRunnable);
            pendingRestoreRunnable = null;
        }
        if (pendingDeviceResyncRunnable != null) {
            mainHandler.removeCallbacks(pendingDeviceResyncRunnable);
        }

        pendingDeviceResyncRunnable = () -> {
            pendingDeviceResyncRunnable = null;
            synchronized (TriggerManager.this) {
                if (!isObserving) return;
                captureAndSaveFixedVolume();
                ensureVolumeAnchor();
                notifyAudioOutputChanged();
            }
        };
        mainHandler.postDelayed(pendingDeviceResyncRunnable, DEVICE_SWITCH_RESYNC_DELAY_MS);
    }

    private void notifyAudioOutputChanged() {
        final AudioOutputInfo info = getCurrentAudioOutputInfo();
        mainHandler.post(() -> {
            for (TriggerListener l : listeners) {
                l.onAudioOutputChanged(info);
            }
        });
    }

    private void setupMediaSession() {
        try {
            if (mediaSession != null) {
                return;
            }

            mediaSession = new MediaSessionCompat(appContext, MEDIA_SESSION_TAG);
            // Do NOT set FLAG_HANDLES_TRANSPORT_CONTROLS to avoid hijacking Next/Previous/Play/Pause
            mediaSession.setFlags(MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS);

            PlaybackStateCompat state = new PlaybackStateCompat.Builder()
                    .setState(PlaybackStateCompat.STATE_NONE, 0, 1.0f)
                    .build();
            mediaSession.setPlaybackState(state);

            mediaSession.setCallback(new MediaSessionCompat.Callback() {
                @Override
                public boolean onMediaButtonEvent(Intent mediaButtonEvent) {
                    if (mediaButtonEvent != null) {
                        KeyEvent event = IntentCompat.getParcelableExtra(
                                mediaButtonEvent, Intent.EXTRA_KEY_EVENT, KeyEvent.class);
                        if (event != null) {
                            int keyCode = event.getKeyCode();
                            // ONLY process Volume UP / DOWN; allow all other media buttons (Next, Prev, Play, Pause) to pass through
                            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                                Log.d(TAG, "Media button volume event captured: " + keyCode);
                                return handleKeyEvent(event);
                            }
                        }
                    }
                    return false; // Return false so OS routes media controls to active music apps
                }
            });

            // Route audio controls to local STREAM_MUSIC so Android native volume pipeline is completely preserved
            mediaSession.setPlaybackToLocal(AudioManager.STREAM_MUSIC);
            mediaSession.setActive(true);
            Log.d(TAG, "MediaSessionCompat initialized for volume only (media controls passed to music apps)");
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

    private void setupBroadcastReceiver() {
        if (volumeReceiver == null) {
            volumeReceiver = new VolumeChangeReceiver();
            IntentFilter filter = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
            // VOLUME_CHANGED_ACTION is sent by the system process, so the receiver must be exported
            ContextCompat.registerReceiver(
                    appContext,
                    volumeReceiver,
                    filter,
                    ContextCompat.RECEIVER_EXPORTED
            );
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

    private void setupContentObserver() {
        if (volumeContentObserver != null) {
            return;
        }
        volumeContentObserver = new ContentObserver(mainHandler) {
            @Override
            public void onChange(boolean selfChange) {
                if (audioManager != null) {
                    int currentVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                    processVolumeChange(-1, currentVol, TriggerEvent.SourceType.CONTENT_OBSERVER_VOLUME);
                }
            }
        };
        try {
            appContext.getContentResolver().registerContentObserver(
                    Settings.System.CONTENT_URI,
                    true,
                    volumeContentObserver
            );
            Log.d(TAG, "Volume ContentObserver registered");
        } catch (Exception e) {
            Log.e(TAG, "Error registering volume ContentObserver", e);
            volumeContentObserver = null;
        }
    }

    private void releaseContentObserver() {
        if (volumeContentObserver != null) {
            try {
                appContext.getContentResolver().unregisterContentObserver(volumeContentObserver);
            } catch (Exception e) {
                Log.e(TAG, "Error unregistering volume ContentObserver", e);
            }
            volumeContentObserver = null;
        }
    }

    /**
     * Handles direct KeyEvent when an Activity is in foreground.
     * Consumes both ACTION_DOWN and ACTION_UP for volume keys when master trigger is enabled,
     * and skips unnecessary fixed-volume restoration because system volume was not modified.
     */
    public boolean handleKeyEvent(KeyEvent event) {
        if (event == null) {
            return false;
        }

        int keyCode = event.getKeyCode();
        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return false;
        }

        SettingsManager settings = SettingsManager.getInstance(appContext);
        if (!settings.isTriggerMasterEnabled()) {
            return false; // Allow system to handle volume freely
        }

        int action = event.getAction();
        if (action == KeyEvent.ACTION_UP) {
            return true; // Consume ACTION_UP to suppress OS volume overlay/click sound
        }
        if (action != KeyEvent.ACTION_DOWN) {
            return false;
        }

        TriggerEvent.EventType type = engine.evaluateKeyEvent(
                action, keyCode, event.getRepeatCount(), nowMs());
        if (type != null) {
            String device = getCurrentAudioOutputInfo().getShortDeviceLabel();
            String detail = String.format(Locale.US, "KeyCode=%d, %s", keyCode, device);
            dispatchEventInternal(
                    new TriggerEvent(type, TriggerEvent.SourceType.KEY_EVENT, detail),
                    false // KeyEvent consumed directly; system volume unchanged
            );
        }
        return true;
    }

    /**
     * Handles volume changes detected from ContentObserver or BroadcastReceiver.
     */
    private synchronized void processVolumeChange(
            int prevFromIntent,
            int currentVolume,
            TriggerEvent.SourceType sourceType
    ) {
        SettingsManager settings = SettingsManager.getInstance(appContext);
        if (!settings.isTriggerMasterEnabled()) {
            engine.syncVolume(currentVolume);
            return;
        }

        int min = getStreamMinVolume();
        int max = audioManager != null ? audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) : 15;
        VolumeTriggerEngine.EvaluationResult result = engine.evaluateVolumeChange(
                prevFromIntent, currentVolume, min, max, nowMs(), sourceType);

        if (!result.isTriggered()) {
            Log.d(TAG, "Volume change ignored (" + result.getReason() + "): "
                    + result.getPreviousVolume() + " -> " + result.getCurrentVolume() + " via " + sourceType);
            return;
        }

        String device = getCurrentAudioOutputInfo().getShortDeviceLabel();
        String detail = String.format(
                Locale.US,
                "%d -> %d (%+d, %s)",
                result.getPreviousVolume(),
                result.getCurrentVolume(),
                result.getDelta(),
                device
        );
        dispatchEventInternal(new TriggerEvent(result.getEventType(), sourceType, detail), true);
    }

    /**
     * Centralized event dispatcher with timer/recipe actions and optional volume lock restoration.
     */
    public void dispatchEvent(TriggerEvent event) {
        dispatchEventInternal(event, true);
    }

    private void dispatchEventInternal(TriggerEvent event, boolean shouldRestoreVolume) {
        if (event == null) return;

        SettingsManager settings = SettingsManager.getInstance(appContext);
        if (!settings.isTriggerMasterEnabled()) {
            return;
        }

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

        if (shouldRestoreVolume) {
            restoreFixedVolume();
        }

        final AudioOutputInfo outputInfo = getCurrentAudioOutputInfo();
        mainHandler.post(() -> {
            for (TriggerListener l : listeners) {
                l.onTriggerEvent(event);
                l.onAudioOutputChanged(outputInfo);
            }
        });
    }

    private long nowMs() {
        return SystemClock.elapsedRealtime();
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

    private class VolumeChangeReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            if ("android.media.VOLUME_CHANGED_ACTION".equals(intent.getAction())) {
                int streamType = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1);
                if (streamType == AudioManager.STREAM_MUSIC || streamType == AudioManager.USE_DEFAULT_STREAM_TYPE) {
                    int volume = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1);
                    int prevVolume = intent.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1);
                    if (volume >= 0) {
                        processVolumeChange(prevVolume, volume, TriggerEvent.SourceType.BROADCAST_RECEIVER);
                    }
                }
            }
        }
    }
}
