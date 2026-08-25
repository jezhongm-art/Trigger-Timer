package com.example.trigger_timer;

import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.text.method.ScrollingMovementMethod;
import android.util.Log;
import android.view.KeyEvent;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.example.trigger_timer.manager.SettingsManager;
import com.example.trigger_timer.manager.TimerManager;
import com.example.trigger_timer.manager.TriggerManager;
import com.example.trigger_timer.model.TriggerEvent;
import com.example.trigger_timer.service.TimerService;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;

import java.util.List;
import java.util.Locale;

public class MainActivity extends AppCompatActivity implements
        TimerManager.TimerListener,
        TriggerManager.TriggerListener {

    private static final String TAG = "MainActivity";

    // UI Elements
    private TextView tvTimerDisplay;
    private TextView tvSetTime;
    private MaterialButton btnStart;
    private MaterialButton btnStop;
    private MaterialSwitch switchVolumeUp;
    private MaterialSwitch switchVolumeDown;
    private LinearLayout btnDurationSelector;
    private TextView tvDurationSelected;
    private ImageView btnSettings;

    // Live Verification & Console
    private TextView tvLastEventTitle;
    private TextView tvDetectionCounts;
    private TextView tvLogConsole;
    private TextView btnClearLog;

    // Managers
    private TimerManager timerManager;
    private TriggerManager triggerManager;
    private SettingsManager settingsManager;

    private final ActivityResultLauncher<String> requestPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), isGranted -> {
                if (isGranted) {
                    TimerService.startService(this);
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_main);

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });

        // Initialize Managers
        settingsManager = SettingsManager.getInstance(this);
        timerManager = TimerManager.getInstance(this);
        triggerManager = TriggerManager.getInstance(this);

        initViews();
        setupListeners();
        updateTimerDisplay(timerManager.getRemainingSeconds(), timerManager.getTotalSeconds());
        checkNotificationPermissionAndStartService();
    }

    @Override
    protected void onResume() {
        super.onResume();
        timerManager.addListener(this);
        triggerManager.addListener(this);
        triggerManager.startMonitoring();
        refreshVerificationUI();
    }

    @Override
    protected void onPause() {
        super.onPause();
        timerManager.removeListener(this);
        triggerManager.removeListener(this);
    }

    private void initViews() {
        tvTimerDisplay = findViewById(R.id.tvTimerDisplay);
        tvSetTime = findViewById(R.id.tvSetTime);
        btnStart = findViewById(R.id.btnStart);
        btnStop = findViewById(R.id.btnStop);
        switchVolumeUp = findViewById(R.id.switchVolumeUp);
        switchVolumeDown = findViewById(R.id.switchVolumeDown);
        btnDurationSelector = findViewById(R.id.btnDurationSelector);
        tvDurationSelected = findViewById(R.id.tvDurationSelected);
        btnSettings = findViewById(R.id.btnSettings);

        tvLastEventTitle = findViewById(R.id.tvLastEventTitle);
        tvDetectionCounts = findViewById(R.id.tvDetectionCounts);
        tvLogConsole = findViewById(R.id.tvLogConsole);
        tvLogConsole.setMovementMethod(new ScrollingMovementMethod());
        btnClearLog = findViewById(R.id.btnClearLog);

        // Load Settings into UI
        switchVolumeUp.setChecked(settingsManager.isVolumeUpTriggerEnabled());
        switchVolumeDown.setChecked(settingsManager.isVolumeDownTriggerEnabled());
        int currentDuration = settingsManager.getDurationSeconds();
        tvDurationSelected.setText(getString(R.string.format_set_time, currentDuration).replace("設定時間 : ", ""));
        tvSetTime.setText(getString(R.string.format_set_time, currentDuration));
    }

    private void setupListeners() {
        // Start / Stop Buttons
        btnStart.setOnClickListener(v -> timerManager.start());
        btnStop.setOnClickListener(v -> timerManager.stop());

        // Switch listeners
        switchVolumeUp.setOnCheckedChangeListener((buttonView, isChecked) -> {
            settingsManager.setVolumeUpTriggerEnabled(isChecked);
            Toast.makeText(this, "音量UPトリガー: " + (isChecked ? "ON" : "OFF"), Toast.LENGTH_SHORT).show();
        });

        switchVolumeDown.setOnCheckedChangeListener((buttonView, isChecked) -> {
            settingsManager.setVolumeDownTriggerEnabled(isChecked);
            Toast.makeText(this, "音量DOWNトリガー: " + (isChecked ? "ON" : "OFF"), Toast.LENGTH_SHORT).show();
        });

        // Duration Selection Dialog
        btnDurationSelector.setOnClickListener(v -> showDurationSelectionDialog());

        // Clear Log Button
        btnClearLog.setOnClickListener(v -> {
            triggerManager.clearHistory();
            refreshVerificationUI();
            tvLogConsole.setText("[Logs cleared]");
        });

        // Settings Button
        btnSettings.setOnClickListener(v -> showSettingsDialog());
    }

    private void showDurationSelectionDialog() {
        String[] options = {"30秒", "60秒", "90秒", "カスタム設定..."};
        new MaterialAlertDialogBuilder(this)
                .setTitle("タイマー時間の設定")
                .setItems(options, (dialog, which) -> {
                    switch (which) {
                        case 0:
                            applyNewDuration(30);
                            break;
                        case 1:
                            applyNewDuration(60);
                            break;
                        case 2:
                            applyNewDuration(90);
                            break;
                        case 3:
                            showCustomDurationInputDialog();
                            break;
                    }
                })
                .show();
    }

    private void showCustomDurationInputDialog() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setHint("秒数を入力 (例: 45)");

        new MaterialAlertDialogBuilder(this)
                .setTitle("タイマー秒数を入力")
                .setView(input)
                .setPositiveButton("設定", (dialog, which) -> {
                    String text = input.getText().toString().trim();
                    if (!text.isEmpty()) {
                        try {
                            int sec = Integer.parseInt(text);
                            if (sec > 0 && sec <= 3600) {
                                applyNewDuration(sec);
                            } else {
                                Toast.makeText(MainActivity.this, "1〜3600秒の間で入力してください", Toast.LENGTH_SHORT).show();
                            }
                        } catch (NumberFormatException e) {
                            Toast.makeText(MainActivity.this, "有効な数値を入力してください", Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton("キャンセル", null)
                .show();
    }

    private void applyNewDuration(int seconds) {
        timerManager.setDuration(seconds);
        tvDurationSelected.setText(seconds + "秒");
        tvSetTime.setText(getString(R.string.format_set_time, seconds));
        updateTimerDisplay(seconds, seconds);
    }

    private void showSettingsDialog() {
        String[] items = {
                "バイブレーション通知: " + (settingsManager.isVibrationEnabled() ? "ON" : "OFF"),
                "サウンド通知: " + (settingsManager.isSoundEnabled() ? "ON" : "OFF"),
                "タイマーリセット"
        };

        new MaterialAlertDialogBuilder(this)
                .setTitle("設定")
                .setItems(items, (dialog, which) -> {
                    if (which == 0) {
                        boolean newVal = !settingsManager.isVibrationEnabled();
                        settingsManager.setVibrationEnabled(newVal);
                        Toast.makeText(this, "バイブレーション: " + (newVal ? "ON" : "OFF"), Toast.LENGTH_SHORT).show();
                    } else if (which == 1) {
                        boolean newVal = !settingsManager.isSoundEnabled();
                        settingsManager.setSoundEnabled(newVal);
                        Toast.makeText(this, "サウンド: " + (newVal ? "ON" : "OFF"), Toast.LENGTH_SHORT).show();
                    } else if (which == 2) {
                        timerManager.reset();
                        Toast.makeText(this, "タイマーをリセットしました", Toast.LENGTH_SHORT).show();
                    }
                })
                .setPositiveButton("閉じる", null)
                .show();
    }

    private void updateTimerDisplay(int remainingSeconds, int totalSeconds) {
        int minutes = remainingSeconds / 60;
        int seconds = remainingSeconds % 60;
        String formatted = String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds);
        tvTimerDisplay.setText(formatted);
    }

    /**
     * Intercept physical and Bluetooth volume key events directly when app is active.
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            int keyCode = event.getKeyCode();
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                boolean handled = triggerManager.handleKeyEvent(event);
                if (handled) {
                    return true; // Prevents default volume overlay
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    // ==========================================
    // TimerManager.TimerListener Callbacks
    // ==========================================
    @Override
    public void onTimerStarted(int totalSeconds) {
        btnStart.setEnabled(false);
        btnStop.setEnabled(true);
        updateTimerDisplay(totalSeconds, totalSeconds);
    }

    @Override
    public void onTimerTick(int remainingSeconds, int totalSeconds) {
        updateTimerDisplay(remainingSeconds, totalSeconds);
    }

    @Override
    public void onTimerStopped(int remainingSeconds) {
        btnStart.setEnabled(true);
        btnStop.setEnabled(false);
    }

    @Override
    public void onTimerFinished() {
        btnStart.setEnabled(false);
        btnStop.setEnabled(false);
        updateTimerDisplay(0, timerManager.getTotalSeconds());
        Toast.makeText(this, "⏰ タイマーが終了しました！", Toast.LENGTH_LONG).show();
    }

    @Override
    public void onTimerStateChanged(TimerManager.TimerState newState) {
        if (newState == TimerManager.TimerState.IDLE || newState == TimerManager.TimerState.STOPPED) {
            btnStart.setEnabled(true);
            btnStop.setEnabled(false);
        } else if (newState == TimerManager.TimerState.RUNNING) {
            btnStart.setEnabled(false);
            btnStop.setEnabled(true);
        } else if (newState == TimerManager.TimerState.FINISHING) {
            btnStart.setEnabled(false);
            btnStop.setEnabled(false);
        }
    }

    // ==========================================
    // TriggerManager.TriggerListener Callbacks
    // ==========================================
    @Override
    public void onTriggerEvent(TriggerEvent event) {
        refreshVerificationUI();
    }

    private void refreshVerificationUI() {
        TriggerEvent lastEvent = triggerManager.getLastEvent();
        if (lastEvent != null) {
            tvLastEventTitle.setText(lastEvent.getDisplayName() + " [" + lastEvent.getFormattedTime() + "]");
            tvDetectionCounts.setText(String.format(
                    Locale.getDefault(),
                    "UP: %d回 / DOWN: %d回 (合計: %d回) via %s",
                    triggerManager.getVolumeUpCount(),
                    triggerManager.getVolumeDownCount(),
                    triggerManager.getTotalCount(),
                    lastEvent.getSourceDisplayName()
            ));
        } else {
            tvLastEventTitle.setText(R.string.last_event_none);
            tvDetectionCounts.setText(String.format(
                    Locale.getDefault(),
                    "UP: %d回 / DOWN: %d回 (合計: %d回)",
                    triggerManager.getVolumeUpCount(),
                    triggerManager.getVolumeDownCount(),
                    triggerManager.getTotalCount()
            ));
        }

        // Update Log Console
        List<TriggerEvent> history = triggerManager.getEventHistory();
        StringBuilder sb = new StringBuilder();
        for (TriggerEvent ev : history) {
            sb.append(ev.toString()).append("\n");
        }
        if (history.isEmpty()) {
            sb.append("[Ready] イヤホンの音量ボタンまたは端末音量キーを押して検知テストを行ってください。\n");
        }
        tvLogConsole.setText(sb.toString());
    }

    private void checkNotificationPermissionAndStartService() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
                return;
            }
        }
        TimerService.startService(this);
    }
}