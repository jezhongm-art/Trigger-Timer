package com.example.trigger_timer.manager;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Manages user settings with asynchronous non-blocking storage operations.
 */
public class SettingsManager {
    private static final String PREF_NAME = "trigger_timer_prefs";
    private static final String KEY_DURATION_SECONDS = "duration_seconds";
    private static final String KEY_TRIGGER_MASTER_ENABLED = "trigger_master_enabled";
    private static final String KEY_VOL_UP_ENABLED = "vol_up_enabled";
    private static final String KEY_VOL_DOWN_ENABLED = "vol_down_enabled";
    private static final String KEY_VIBRATION_ENABLED = "vibration_enabled";
    private static final String KEY_SOUND_ENABLED = "sound_enabled";
    private static final String KEY_FIXED_VOLUME_INDEX = "fixed_volume_index";
    private static final String KEY_FIXED_VOLUME_PERCENT = "fixed_volume_percent";
    private static final String KEY_FIXED_VOLUME_LOCK_ENABLED = "fixed_volume_lock_enabled";
    private static final String KEY_SILENT_KEEP_ALIVE_ENABLED = "silent_keep_alive_enabled";

    private static final int DEFAULT_DURATION = 30;

    private static SettingsManager instance;
    private final SharedPreferences preferences;

    private SettingsManager(Context context) {
        preferences = context.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public static synchronized SettingsManager getInstance(Context context) {
        if (instance == null) {
            instance = new SettingsManager(context);
        }
        return instance;
    }

    public int getDurationSeconds() {
        return preferences.getInt(KEY_DURATION_SECONDS, DEFAULT_DURATION);
    }

    public void setDurationSeconds(int seconds) {
        preferences.edit().putInt(KEY_DURATION_SECONDS, seconds).apply();
    }

    public boolean isTriggerMasterEnabled() {
        return preferences.getBoolean(KEY_TRIGGER_MASTER_ENABLED, true);
    }

    public void setTriggerMasterEnabled(boolean enabled) {
        preferences.edit().putBoolean(KEY_TRIGGER_MASTER_ENABLED, enabled).apply();
    }

    public boolean isVolumeUpTriggerEnabled() {
        return preferences.getBoolean(KEY_VOL_UP_ENABLED, true);
    }

    public void setVolumeUpTriggerEnabled(boolean enabled) {
        preferences.edit().putBoolean(KEY_VOL_UP_ENABLED, enabled).apply();
    }

    public boolean isVolumeDownTriggerEnabled() {
        return preferences.getBoolean(KEY_VOL_DOWN_ENABLED, true);
    }

    public void setVolumeDownTriggerEnabled(boolean enabled) {
        preferences.edit().putBoolean(KEY_VOL_DOWN_ENABLED, enabled).apply();
    }

    public boolean isVibrationEnabled() {
        return preferences.getBoolean(KEY_VIBRATION_ENABLED, true);
    }

    public void setVibrationEnabled(boolean enabled) {
        preferences.edit().putBoolean(KEY_VIBRATION_ENABLED, enabled).apply();
    }

    public boolean isSoundEnabled() {
        return preferences.getBoolean(KEY_SOUND_ENABLED, true);
    }

    public void setSoundEnabled(boolean enabled) {
        preferences.edit().putBoolean(KEY_SOUND_ENABLED, enabled).apply();
    }

    public int getFixedVolumeIndex() {
        return preferences.getInt(KEY_FIXED_VOLUME_INDEX, -1);
    }

    public void setFixedVolumeIndex(int volumeIndex) {
        preferences.edit().putInt(KEY_FIXED_VOLUME_INDEX, volumeIndex).apply();
    }

    public int getFixedVolumePercent() {
        return preferences.getInt(KEY_FIXED_VOLUME_PERCENT, -1);
    }

    public void setFixedVolumePercent(int percent) {
        preferences.edit().putInt(KEY_FIXED_VOLUME_PERCENT, percent).apply();
    }

    public boolean isFixedVolumeLockEnabled() {
        return preferences.getBoolean(KEY_FIXED_VOLUME_LOCK_ENABLED, true);
    }

    public void setFixedVolumeLockEnabled(boolean enabled) {
        preferences.edit().putBoolean(KEY_FIXED_VOLUME_LOCK_ENABLED, enabled).apply();
    }

    public boolean isSilentKeepAliveEnabled() {
        return preferences.getBoolean(KEY_SILENT_KEEP_ALIVE_ENABLED, true);
    }

    public void setSilentKeepAliveEnabled(boolean enabled) {
        preferences.edit().putBoolean(KEY_SILENT_KEEP_ALIVE_ENABLED, enabled).apply();
    }
}
