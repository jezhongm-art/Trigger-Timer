package com.example.trigger_timer.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import com.example.trigger_timer.MainActivity;
import com.example.trigger_timer.R;
import com.example.trigger_timer.manager.RecipeExecutionManager;
import com.example.trigger_timer.manager.SettingsManager;
import com.example.trigger_timer.manager.TimerManager;
import com.example.trigger_timer.manager.TriggerManager;
import com.example.trigger_timer.model.TrainingStep;

public class TimerService extends Service implements TimerManager.TimerListener {
    private static final String TAG = "TimerService";
    public static final String CHANNEL_ID = "trigger_timer_service_channel";
    public static final int NOTIFICATION_ID = 1001;

    public static final String ACTION_START_SERVICE = "com.example.trigger_timer.action.START";
    public static final String ACTION_STOP_SERVICE = "com.example.trigger_timer.action.STOP";

    private NotificationManager notificationManager;
    private TimerManager timerManager;
    private TriggerManager triggerManager;

    public static void startService(Context context) {
        Intent intent = new Intent(context, TimerService.class);
        intent.setAction(ACTION_START_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    public static void stopService(Context context) {
        Intent intent = new Intent(context, TimerService.class);
        intent.setAction(ACTION_STOP_SERVICE);
        context.stopService(intent);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Log.d(TAG, "TimerService onCreate");
        notificationManager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        timerManager = TimerManager.getInstance(this);
        triggerManager = TriggerManager.getInstance(this);

        createNotificationChannel();
        timerManager.addListener(this);
        
        SettingsManager settings = SettingsManager.getInstance(this);
        if (settings.isTriggerMasterEnabled()) {
            triggerManager.startMonitoring();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP_SERVICE.equals(intent.getAction())) {
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        Notification notification = buildNotification(
                getString(R.string.service_notification_title),
                getString(R.string.service_notification_desc)
        );

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }

        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        Log.i(TAG, "onTaskRemoved: App task removed by user from Recents. Terminating all background processes.");

        try {
            // 1. Stop all timer and recipe operations
            if (timerManager != null) {
                timerManager.removeListener(this);
                timerManager.stop();
            }
            RecipeExecutionManager.getInstance(this).stopRecipe();

            // 2. Stop trigger monitoring and release all audio/media resources
            if (triggerManager != null) {
                triggerManager.stopMonitoring();
            }

            // 3. Remove foreground notification and terminate service
            stopForeground(true);
            stopSelf();
        } catch (Exception e) {
            Log.e(TAG, "Error in onTaskRemoved", e);
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        Log.d(TAG, "TimerService onDestroy");
        if (timerManager != null) {
            timerManager.removeListener(this);
            timerManager.stop();
        }
        if (triggerManager != null) {
            triggerManager.stopMonitoring();
        }
        stopForeground(true);
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "Trigger Timer Service",
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("Background monitoring for earphone volume triggers");
            if (notificationManager != null) {
                notificationManager.createNotificationChannel(channel);
            }
        }
    }

    private Notification buildNotification(String title, String content) {
        Intent notificationIntent = new Intent(this, MainActivity.class);
        notificationIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pendingIntent = PendingIntent.getActivity(
                this,
                0,
                notificationIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0)
        );

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(title)
                .setContentText(content)
                .setSmallIcon(R.drawable.ic_timer)
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
    }

    private void updateNotification(String title, String content) {
        if (notificationManager != null) {
            notificationManager.notify(NOTIFICATION_ID, buildNotification(title, content));
        }
    }

    @Override
    public void onTimerStarted(int totalSeconds) {
        RecipeExecutionManager rem = RecipeExecutionManager.getInstance(this);
        if (rem.isRecipeActive() && rem.getActiveRecipe() != null) {
            updateNotification(rem.getActiveRecipe().getName() + " - タイマー開始", "イヤホン音量DOWNで停止");
        } else {
            updateNotification("タイマー動作中: " + totalSeconds + "秒", "イヤホン音量DOWNで停止");
        }
    }

    @Override
    public void onTimerTick(int remainingSeconds, int totalSeconds) {
        int minutes = remainingSeconds / 60;
        int seconds = remainingSeconds % 60;
        String timeStr = String.format(java.util.Locale.getDefault(), "%02d:%02d", minutes, seconds);

        RecipeExecutionManager rem = RecipeExecutionManager.getInstance(this);
        if (rem.isRecipeActive() && rem.getActiveRecipe() != null) {
            TrainingStep current = rem.getCurrentStep();
            String stepStr = current != null ? current.getTitle() : "REST";
            updateNotification(rem.getActiveRecipe().getName() + " [" + stepStr + "]", "残り時間: " + timeStr + " (音量DOWNで停止)");
        } else {
            updateNotification("残り時間: " + timeStr, "イヤホン音量DOWNで停止");
        }
    }

    @Override
    public void onTimerStopped(int remainingSeconds) {
        RecipeExecutionManager rem = RecipeExecutionManager.getInstance(this);
        if (rem.isRecipeActive() && rem.getActiveRecipe() != null) {
            updateNotification(rem.getActiveRecipe().getName() + " [一時停止]", "イヤホン音量UPで再開");
        } else {
            updateNotification("タイマー停止中", "イヤホン音量UPでスタート");
        }
    }

    @Override
    public void onTimerFinished() {
        RecipeExecutionManager rem = RecipeExecutionManager.getInstance(this);
        if (rem.isRecipeActive() && rem.getActiveRecipe() != null) {
            updateNotification(rem.getActiveRecipe().getName() + " - インターバル終了", "次のセットへ進みます");
        } else {
            updateNotification("タイマー終了！", "イヤホン音量UPで再スタート");
        }
    }

    @Override
    public void onTimerStateChanged(TimerManager.TimerState newState) {}
}
