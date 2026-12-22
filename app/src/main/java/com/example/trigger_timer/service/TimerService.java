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
import android.os.PowerManager;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;

import com.example.trigger_timer.MainActivity;
import com.example.trigger_timer.R;
import com.example.trigger_timer.manager.RecipeExecutionManager;
import com.example.trigger_timer.manager.SettingsManager;
import com.example.trigger_timer.manager.TimerManager;
import com.example.trigger_timer.manager.TriggerManager;
import com.example.trigger_timer.model.StepType;
import com.example.trigger_timer.model.TrainingRecipe;
import com.example.trigger_timer.model.TrainingStep;

import java.util.Locale;

public class TimerService extends Service implements
        TimerManager.TimerListener,
        RecipeExecutionManager.RecipeExecutionListener {
    private static final String TAG = "TimerService";
    private static final String WAKE_LOCK_TAG = "TriggerTimer:CountdownWakeLock";
    public static final String CHANNEL_ID = "trigger_timer_service_channel";
    public static final int NOTIFICATION_ID = 1001;

    public static final String ACTION_START_SERVICE = "com.example.trigger_timer.action.START";
    public static final String ACTION_STOP_SERVICE = "com.example.trigger_timer.action.STOP";

    private NotificationManager notificationManager;
    private TimerManager timerManager;
    private TriggerManager triggerManager;
    private RecipeExecutionManager recipeExecutionManager;
    private PowerManager.WakeLock countdownWakeLock;

    public static void startService(Context context) {
        if (context == null) return;
        try {
            Intent intent = new Intent(context, TimerService.class);
            intent.setAction(ACTION_START_SERVICE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to start TimerService", e);
        }
    }

    public static void stopService(Context context) {
        if (context == null) return;
        try {
            Intent intent = new Intent(context, TimerService.class);
            intent.setAction(ACTION_STOP_SERVICE);
            context.stopService(intent);
        } catch (Exception e) {
            Log.e(TAG, "Failed to stop TimerService", e);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Log.d(TAG, "TimerService onCreate");
        notificationManager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        timerManager = TimerManager.getInstance(this);
        triggerManager = TriggerManager.getInstance(this);
        recipeExecutionManager = RecipeExecutionManager.getInstance(this);

        createNotificationChannel();
        timerManager.addListener(this);
        recipeExecutionManager.addListener(this);

        SettingsManager settings = SettingsManager.getInstance(this);
        if (settings.isTriggerMasterEnabled()) {
            triggerManager.startMonitoring();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP_SERVICE.equals(intent.getAction())) {
            releaseWakeLock();
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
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
            releaseWakeLock();

            if (timerManager != null) {
                timerManager.removeListener(this);
                timerManager.stop();
            }
            if (recipeExecutionManager != null) {
                recipeExecutionManager.removeListener(this);
                recipeExecutionManager.stopRecipe();
            }
            if (triggerManager != null) {
                triggerManager.stopMonitoring();
            }

            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
            stopSelf();
        } catch (Exception e) {
            Log.e(TAG, "Error in onTaskRemoved", e);
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        Log.d(TAG, "TimerService onDestroy");
        releaseWakeLock();
        if (timerManager != null) {
            timerManager.removeListener(this);
            timerManager.stop();
        }
        if (recipeExecutionManager != null) {
            recipeExecutionManager.removeListener(this);
        }
        if (triggerManager != null) {
            triggerManager.stopMonitoring();
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private synchronized void acquireWakeLock(int totalSeconds) {
        releaseWakeLock();
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                countdownWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG);
                countdownWakeLock.setReferenceCounted(false);
                long timeoutMs = (Math.max(1, totalSeconds) + 30L) * 1000L;
                countdownWakeLock.acquire(timeoutMs);
                Log.d(TAG, "Acquired PARTIAL_WAKE_LOCK with timeout=" + timeoutMs + "ms");
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to acquire WakeLock", e);
        }
    }

    private synchronized void releaseWakeLock() {
        if (countdownWakeLock != null) {
            try {
                if (countdownWakeLock.isHeld()) {
                    countdownWakeLock.release();
                    Log.d(TAG, "Released PARTIAL_WAKE_LOCK");
                }
            } catch (Exception e) {
                Log.e(TAG, "Failed to release WakeLock", e);
            } finally {
                countdownWakeLock = null;
            }
        }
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
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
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

    // ==========================================
    // TimerManager.TimerListener
    // ==========================================
    @Override
    public void onTimerStarted(int totalSeconds) {
        acquireWakeLock(totalSeconds);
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
        String timeStr = String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds);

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
        releaseWakeLock();
        RecipeExecutionManager rem = RecipeExecutionManager.getInstance(this);
        if (rem.isRecipeActive() && rem.getActiveRecipe() != null) {
            TrainingStep current = rem.getCurrentStep();
            if (current != null && current.getType() == StepType.SET) {
                updateNotification(
                        rem.getActiveRecipe().getName() + " [" + current.getTitle() + "]",
                        getString(R.string.hint_recipe_set_complete)
                );
            } else {
                updateNotification(rem.getActiveRecipe().getName() + " [一時停止]", "イヤホン音量UPで再開");
            }
        } else {
            updateNotification("タイマー停止中", "イヤホン音量UPでスタート");
        }
    }

    @Override
    public void onTimerFinished() {
        releaseWakeLock();
        RecipeExecutionManager rem = RecipeExecutionManager.getInstance(this);
        if (rem.isRecipeActive() && rem.getActiveRecipe() != null) {
            updateNotification(rem.getActiveRecipe().getName() + " - インターバル終了", "次のセットへ進みます");
        } else {
            updateNotification("タイマー終了！", "イヤホン音量UPで再スタート");
        }
    }

    @Override
    public void onTimerStateChanged(TimerManager.TimerState newState) {
    }

    // ==========================================
    // RecipeExecutionManager.RecipeExecutionListener
    // ==========================================
    @Override
    public void onRecipeStarted(TrainingRecipe recipe) {
        if (recipe == null) return;
        TrainingStep current = recipeExecutionManager != null ? recipeExecutionManager.getCurrentStep() : null;
        if (current != null && current.getType() == StepType.SET) {
            updateNotification(
                    recipe.getName() + " [" + current.getTitle() + "]",
                    getString(R.string.hint_recipe_set_complete)
            );
        } else {
            updateNotification(recipe.getName() + " - 開始", "イヤホン音量操作で進行できます");
        }
    }

    @Override
    public void onRecipeStepChanged(TrainingRecipe recipe, int stepIndex, TrainingStep currentStep, TrainingStep nextStep) {
        if (recipe == null || currentStep == null) return;
        if (currentStep.getType() == StepType.SET) {
            updateNotification(
                    recipe.getName() + " [" + currentStep.getTitle() + "]",
                    getString(R.string.hint_recipe_set_complete)
            );
        } else if (currentStep.getType() == StepType.REST) {
            updateNotification(
                    recipe.getName() + " [" + currentStep.getTitle() + "]",
                    "インターバル休憩: " + currentStep.getFormattedDuration()
            );
        }
    }

    @Override
    public void onRecipeCompleted(TrainingRecipe recipe) {
        releaseWakeLock();
        String name = recipe != null ? recipe.getName() : "メニュー";
        updateNotification(name + " - 完了", "全種目・全セットが完了しました");
    }

    @Override
    public void onRecipeStopped() {
        releaseWakeLock();
        updateNotification(
                getString(R.string.service_notification_title),
                getString(R.string.service_notification_desc)
        );
    }
}
