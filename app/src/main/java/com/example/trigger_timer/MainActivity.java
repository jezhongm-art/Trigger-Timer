package com.example.trigger_timer;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.text.method.ScrollingMovementMethod;
import android.util.Log;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.cardview.widget.CardView;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.example.trigger_timer.manager.RecipeExecutionManager;
import com.example.trigger_timer.manager.RecipeManager;
import com.example.trigger_timer.manager.SettingsManager;
import com.example.trigger_timer.manager.TimerManager;
import com.example.trigger_timer.manager.TriggerManager;
import com.example.trigger_timer.model.StepType;
import com.example.trigger_timer.model.TrainingRecipe;
import com.example.trigger_timer.model.TrainingStep;
import com.example.trigger_timer.model.TriggerEvent;
import com.example.trigger_timer.service.TimerService;
import com.example.trigger_timer.ui.BaseTriggerActivity;
import com.example.trigger_timer.ui.RecipeListActivity;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;

import java.util.List;
import java.util.Locale;

public class MainActivity extends BaseTriggerActivity implements
        TimerManager.TimerListener,
        TriggerManager.TriggerListener,
        RecipeExecutionManager.RecipeExecutionListener {

    private static final String TAG = "MainActivity";

    // UI Elements - Header Views
    private ImageView btnOpenNutritionCalendar;
    private ImageView btnOpenRecipes;
    private ImageView btnOpenAiChat;
    private ImageView btnSettings;
    private CardView cardRecipeBanner;

    // UI Elements - Timer & Recipe Banner
    private LinearLayout layoutRecipeStatus;
    private TextView tvActiveRecipeName;
    private TextView tvRecipeStepBadge;
    private TextView tvRecipeNextStep;
    private TextView btnExitRecipe;
    private TextView tvTimerLabel;
    private TextView tvTimerDisplay;
    private TextView tvSetTime;
    private MaterialButton btnStart;
    private MaterialButton btnStop;
    private MaterialButton btnRestart;
    private MaterialButton btnSkip;

    // UI Elements - Settings Cards
    private MaterialSwitch switchMasterTrigger;
    private TextView tvFixedVolumeStatus;
    private TextView tvAudioOutputStatus;
    private LinearLayout layoutSubTriggers;
    private MaterialSwitch switchVolumeUp;
    private MaterialSwitch switchVolumeDown;
    private CardView cardStandardDuration;
    private LinearLayout btnDurationSelector;
    private TextView tvDurationSelected;

    // Live Verification & Console
    private TextView tvLastEventTitle;
    private TextView tvDetectionCounts;
    private TextView tvLogConsole;
    private TextView btnClearLog;

    // Managers
    private TimerManager timerManager;
    private TriggerManager triggerManager;
    private SettingsManager settingsManager;
    private RecipeExecutionManager recipeExecutionManager;
    private RecipeManager recipeManager;

    private final ActivityResultLauncher<String> requestPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), isGranted -> {
                if (!isGranted) {
                    Toast.makeText(
                            this,
                            "通知権限が未許可のため通知は非表示になりますが、バックグラウンド監視を起動します（設定から許可を推奨）",
                            Toast.LENGTH_LONG
                    ).show();
                }
                TimerService.startService(this);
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
        recipeManager = RecipeManager.getInstance(this);
        recipeExecutionManager = RecipeExecutionManager.getInstance(this);

        initViews();
        setupListeners();
        checkNotificationPermissionAndStartService();
    }

    @Override
    protected void onResume() {
        super.onResume();
        timerManager.addListener(this);
        triggerManager.addListener(this);
        recipeExecutionManager.addListener(this);

        // Synchronize Master Trigger monitoring state based on saved preferences
        if (settingsManager.isTriggerMasterEnabled()) {
            triggerManager.startMonitoring();
        } else {
            triggerManager.stopMonitoring();
        }

        if (settingsManager.isTriggerMasterEnabled() || timerManager.isRunning()) {
            try {
                TimerService.startService(this);
            } catch (Exception e) {
                Log.w(TAG, "Unable to ensure TimerService in onResume", e);
            }
        }

        // Single Source of Truth: Always synchronize UI based on current actual state
        syncTimerAndRecipeUI();
        updateMasterTriggerUI(settingsManager.isTriggerMasterEnabled());
        updateAudioOutputStatusUI(triggerManager.getCurrentAudioOutputInfo());
        refreshVerificationUI();
    }

    @Override
    protected void onPause() {
        super.onPause();
        timerManager.removeListener(this);
        triggerManager.removeListener(this);
        recipeExecutionManager.removeListener(this);
    }

    private void initViews() {
        btnOpenNutritionCalendar = findViewById(R.id.btnOpenNutritionCalendar);
        btnOpenRecipes = findViewById(R.id.btnOpenRecipes);
        btnOpenAiChat = findViewById(R.id.btnOpenAiChat);
        btnSettings = findViewById(R.id.btnSettings);
        cardRecipeBanner = findViewById(R.id.cardRecipeBanner);

        layoutRecipeStatus = findViewById(R.id.layoutRecipeStatus);
        tvActiveRecipeName = findViewById(R.id.tvActiveRecipeName);
        tvRecipeStepBadge = findViewById(R.id.tvRecipeStepBadge);
        tvRecipeNextStep = findViewById(R.id.tvRecipeNextStep);
        btnExitRecipe = findViewById(R.id.btnExitRecipe);
        tvTimerLabel = findViewById(R.id.tvTimerLabel);
        tvTimerDisplay = findViewById(R.id.tvTimerDisplay);
        tvSetTime = findViewById(R.id.tvSetTime);
        btnStart = findViewById(R.id.btnStart);
        btnStop = findViewById(R.id.btnStop);
        btnRestart = findViewById(R.id.btnRestart);
        btnSkip = findViewById(R.id.btnSkip);

        switchMasterTrigger = findViewById(R.id.switchMasterTrigger);
        tvFixedVolumeStatus = findViewById(R.id.tvFixedVolumeStatus);
        tvAudioOutputStatus = findViewById(R.id.tvAudioOutputStatus);
        layoutSubTriggers = findViewById(R.id.layoutSubTriggers);
        switchVolumeUp = findViewById(R.id.switchVolumeUp);
        switchVolumeDown = findViewById(R.id.switchVolumeDown);
        cardStandardDuration = findViewById(R.id.cardStandardDuration);
        btnDurationSelector = findViewById(R.id.btnDurationSelector);
        tvDurationSelected = findViewById(R.id.tvDurationSelected);

        tvLastEventTitle = findViewById(R.id.tvLastEventTitle);
        tvDetectionCounts = findViewById(R.id.tvDetectionCounts);
        tvLogConsole = findViewById(R.id.tvLogConsole);
        tvLogConsole.setMovementMethod(new ScrollingMovementMethod());
        btnClearLog = findViewById(R.id.btnClearLog);

        // Load Settings into UI
        switchMasterTrigger.setChecked(settingsManager.isTriggerMasterEnabled());
        switchVolumeUp.setChecked(settingsManager.isVolumeUpTriggerEnabled());
        switchVolumeDown.setChecked(settingsManager.isVolumeDownTriggerEnabled());
        int currentDuration = settingsManager.getDurationSeconds();
        tvDurationSelected.setText(currentDuration + "秒");
        tvSetTime.setText(getString(R.string.format_set_time, currentDuration));
        updateMasterTriggerUI(settingsManager.isTriggerMasterEnabled());
        updateAudioOutputStatusUI(triggerManager.getCurrentAudioOutputInfo());
    }

    private void setupListeners() {
        if (btnOpenNutritionCalendar != null) {
            btnOpenNutritionCalendar.setOnClickListener(v -> openNutritionCalendarActivity());
        }
        btnOpenRecipes.setOnClickListener(v -> openRecipeListActivity());
        btnOpenAiChat.setOnClickListener(v -> openAiChatActivity());
        cardRecipeBanner.setOnClickListener(v -> openRecipeListActivity());

        btnExitRecipe.setOnClickListener(v -> {
            recipeExecutionManager.stopRecipe();
            Toast.makeText(this, "通常タイマーモードに戻りました", Toast.LENGTH_SHORT).show();
            syncTimerAndRecipeUI();
        });

        btnStart.setOnClickListener(v -> {
            if (recipeExecutionManager.isRecipeActive()) {
                recipeExecutionManager.handleVolumeUpTrigger();
            } else {
                timerManager.start();
            }
        });

        btnStop.setOnClickListener(v -> {
            if (recipeExecutionManager.isRecipeActive()) {
                recipeExecutionManager.handleVolumeDownTrigger();
            } else {
                timerManager.stop();
            }
        });

        btnRestart.setOnClickListener(v -> {
            if (recipeExecutionManager.isRecipeActive()) {
                recipeExecutionManager.restartCurrentStep();
            } else {
                timerManager.restart();
            }
        });

        btnSkip.setOnClickListener(v -> {
            if (recipeExecutionManager.isRecipeActive()) {
                recipeExecutionManager.skipCurrentStep();
            }
        });

        // Master Trigger Toggle Switch (User Manual Toggle)
        switchMasterTrigger.setOnCheckedChangeListener((buttonView, isChecked) -> {
            triggerManager.onUserToggleMasterTrigger(isChecked);
            updateMasterTriggerUI(isChecked);
            if (isChecked) {
                int percent = settingsManager.getFixedVolumePercent();
                Toast.makeText(this, "トリガー機能: ON (固定音量: " + (percent >= 0 ? percent + "%" : "現在値") + ")", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "トリガー機能: OFF (自由に音量調整可能)", Toast.LENGTH_SHORT).show();
            }
        });

        switchVolumeUp.setOnCheckedChangeListener((buttonView, isChecked) -> {
            settingsManager.setVolumeUpTriggerEnabled(isChecked);
            Toast.makeText(this, "音量UPトリガー: " + (isChecked ? "ON" : "OFF"), Toast.LENGTH_SHORT).show();
        });

        switchVolumeDown.setOnCheckedChangeListener((buttonView, isChecked) -> {
            settingsManager.setVolumeDownTriggerEnabled(isChecked);
            Toast.makeText(this, "音量DOWNトリガー: " + (isChecked ? "ON" : "OFF"), Toast.LENGTH_SHORT).show();
        });

        btnDurationSelector.setOnClickListener(v -> showDurationSelectionDialog());

        btnClearLog.setOnClickListener(v -> {
            triggerManager.clearHistory();
            refreshVerificationUI();
            tvLogConsole.setText("[ログをクリアしました]");
        });

        btnSettings.setOnClickListener(v -> showSettingsDialog());
    }

    private void updateMasterTriggerUI(boolean isEnabled) {
        if (isEnabled) {
            if (settingsManager.isFixedVolumeLockEnabled()) {
                int percent = settingsManager.getFixedVolumePercent();
                if (percent < 0) {
                    triggerManager.captureAndSaveFixedVolume();
                    percent = settingsManager.getFixedVolumePercent();
                }
                tvFixedVolumeStatus.setText("固定音量: " + (percent >= 0 ? percent + "%" : "現在値") + " (現在値で固定中)");
            } else {
                tvFixedVolumeStatus.setText("固定音量復元: OFF (音量フリー追従・境界回避のみ)");
            }
            tvFixedVolumeStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_cyan));
            layoutSubTriggers.setAlpha(1.0f);
            switchVolumeUp.setEnabled(true);
            switchVolumeDown.setEnabled(true);
        } else {
            tvFixedVolumeStatus.setText("固定音量: OFF (自由に音量調整可能)");
            tvFixedVolumeStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary));
            layoutSubTriggers.setAlpha(0.4f);
            switchVolumeUp.setEnabled(false);
            switchVolumeDown.setEnabled(false);
        }
    }

    private void updateAudioOutputStatusUI(TriggerManager.AudioOutputInfo info) {
        if (tvAudioOutputStatus != null && info != null) {
            tvAudioOutputStatus.setText(info.formatDisplay());
        }
    }

    private void openRecipeListActivity() {
        Intent intent = new Intent(this, RecipeListActivity.class);
        startActivity(intent);
    }

    /**
     * Single Source of Truth state synchronizer for UI.
     * Completely eliminates stale or out-of-sync timer / recipe UI states.
     */
    private void syncTimerAndRecipeUI() {
        boolean isRunning = timerManager.isRunning();
        int remaining = timerManager.getRemainingSeconds();
        int total = timerManager.getTotalSeconds();

        if (recipeExecutionManager.isRecipeActive()) {
            TrainingRecipe recipe = recipeExecutionManager.getActiveRecipe();
            TrainingStep current = recipeExecutionManager.getCurrentStep();
            TrainingStep next = recipeExecutionManager.getNextStep();

            layoutRecipeStatus.setVisibility(View.VISIBLE);
            cardStandardDuration.setVisibility(View.GONE);
            btnRestart.setVisibility(View.VISIBLE);
            btnRestart.setEnabled(true);
            btnSkip.setVisibility(View.VISIBLE);
            btnSkip.setEnabled(true);

            if (recipe != null) {
                tvActiveRecipeName.setText(recipe.getName());
            }

            if (current != null) {
                String exName = current.getExerciseName();
                int setNum = current.getSetNumber();
                int totalSets = current.getTotalSetsInExercise();

                if (current.getType() == StepType.SET) {
                    btnRestart.setEnabled(false);
                    tvRecipeStepBadge.setText(exName + " [SET " + setNum + " / " + totalSets + "]");
                    tvRecipeStepBadge.setBackgroundResource(R.drawable.bg_badge_set);
                    tvRecipeStepBadge.setTextColor(ContextCompat.getColor(this, R.color.accent_light));
                    tvTimerLabel.setText(exName + " (セット " + setNum + " 実施中)");
                    tvSetTime.setText(R.string.hint_recipe_set_complete);
                    btnStart.setText("セット完了");
                    btnStart.setEnabled(true);
                    btnStop.setEnabled(false);

                    // For SET step, show default / target interval or 00:00
                    updateTimerDisplay(0, 0);
                } else if (current.getType() == StepType.REST) {
                    btnRestart.setEnabled(true);
                    tvRecipeStepBadge.setText(exName + " [インターバル]");
                    tvRecipeStepBadge.setBackgroundResource(R.drawable.bg_badge_rest);
                    tvRecipeStepBadge.setTextColor(ContextCompat.getColor(this, R.color.status_green));
                    tvTimerLabel.setText(exName + " - インターバル休憩");
                    tvSetTime.setText("設定時間 : " + current.getFormattedDuration());

                    if (isRunning) {
                        btnStart.setText("スタート");
                        btnStart.setEnabled(false);
                        btnStop.setEnabled(true);
                        updateTimerDisplay(remaining, total > 0 ? total : current.getDurationSeconds());
                    } else {
                        int dur = current.getDurationSeconds();
                        int dispSec = remaining > 0 ? remaining : dur;
                        btnStart.setText(dispSec == dur ? "スタート" : "再開");
                        btnStart.setEnabled(true);
                        btnStop.setEnabled(false);
                        updateTimerDisplay(dispSec, dur);
                    }
                }

                if (next != null) {
                    tvRecipeNextStep.setText("次: " + next.getTitle());
                } else {
                    tvRecipeNextStep.setText("次: メニュー完了");
                }
            }
        } else {
            // Standard Single Timer Mode
            layoutRecipeStatus.setVisibility(View.GONE);
            cardStandardDuration.setVisibility(View.VISIBLE);
            tvTimerLabel.setText(R.string.label_timer);
            btnStart.setText(R.string.btn_start);

            // In standalone timer mode, Skip is hidden/disabled as specified
            btnSkip.setVisibility(View.GONE);
            btnSkip.setEnabled(false);
            btnRestart.setVisibility(View.VISIBLE);
            btnRestart.setEnabled(true);

            int setDuration = settingsManager.getDurationSeconds();
            tvSetTime.setText(getString(R.string.format_set_time, setDuration));

            if (isRunning) {
                btnStart.setEnabled(false);
                btnStop.setEnabled(true);
                updateTimerDisplay(remaining, total);
            } else {
                btnStart.setEnabled(true);
                btnStop.setEnabled(false);
                // When completely stopped, display initial duration
                int displaySec = remaining > 0 ? remaining : setDuration;
                updateTimerDisplay(displaySec, setDuration);
            }
        }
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

    private void openAiChatActivity() {
        Intent intent = new Intent(this, com.example.trigger_timer.ui.AiChatActivity.class);
        startActivity(intent);
    }

    private void openNutritionCalendarActivity() {
        Intent intent = new Intent(this, com.example.trigger_timer.ui.NutritionCalendarActivity.class);
        startActivity(intent);
    }

    private void applyNewDuration(int seconds) {
        timerManager.setDuration(seconds);
        tvDurationSelected.setText(seconds + "秒");
        tvSetTime.setText(getString(R.string.format_set_time, seconds));
        updateTimerDisplay(seconds, seconds);
    }

    private void showSettingsDialog() {
        String[] items = {
                "食事・栄養カレンダー",
                "Gemini AI 設定 (APIキー)",
                "バイブレーション通知: " + (settingsManager.isVibrationEnabled() ? "ON" : "OFF"),
                "サウンド通知: " + (settingsManager.isSoundEnabled() ? "ON" : "OFF"),
                "音量を固定値へ自動復元: " + (settingsManager.isFixedVolumeLockEnabled() ? "ON" : "OFF"),
                "無音・画面OFF互換モード: " + (settingsManager.isSilentKeepAliveEnabled() ? "ON" : "OFF"),
                "イヤホンが反応しない場合のチェック",
                "タイマーリセット"
        };

        new MaterialAlertDialogBuilder(this)
                .setTitle("設定")
                .setItems(items, (dialog, which) -> {
                    if (which == 0) {
                        openNutritionCalendarActivity();
                    } else if (which == 1) {
                        new com.example.trigger_timer.ui.dialog.GeminiSettingsDialog(this, null).show();
                    } else if (which == 2) {
                        boolean newVal = !settingsManager.isVibrationEnabled();
                        settingsManager.setVibrationEnabled(newVal);
                        Toast.makeText(this, "バイブレーション: " + (newVal ? "ON" : "OFF"), Toast.LENGTH_SHORT).show();
                    } else if (which == 3) {
                        boolean newVal = !settingsManager.isSoundEnabled();
                        settingsManager.setSoundEnabled(newVal);
                        Toast.makeText(this, "サウンド: " + (newVal ? "ON" : "OFF"), Toast.LENGTH_SHORT).show();
                    } else if (which == 4) {
                        boolean newVal = !settingsManager.isFixedVolumeLockEnabled();
                        settingsManager.setFixedVolumeLockEnabled(newVal);
                        updateMasterTriggerUI(settingsManager.isTriggerMasterEnabled());
                        Toast.makeText(this, "音量の固定値自動復元: " + (newVal ? "ON" : "OFF"), Toast.LENGTH_SHORT).show();
                    } else if (which == 5) {
                        boolean newVal = !settingsManager.isSilentKeepAliveEnabled();
                        settingsManager.setSilentKeepAliveEnabled(newVal);
                        triggerManager.syncKeepAliveState();
                        Toast.makeText(this, "無音・画面OFF互換モード: " + (newVal ? "ON" : "OFF"), Toast.LENGTH_SHORT).show();
                    } else if (which == 6) {
                        showEarphoneDiagnosticDialog();
                    } else if (which == 7) {
                        timerManager.reset();
                        syncTimerAndRecipeUI();
                        Toast.makeText(this, "タイマーをリセットしました", Toast.LENGTH_SHORT).show();
                    }
                })
                .setPositiveButton("閉じる", null)
                .show();
    }

    private void showEarphoneDiagnosticDialog() {
        TriggerManager.AudioOutputInfo info = triggerManager.getCurrentAudioOutputInfo();
        String message = "【現在のオーディオ状態】\n"
                + info.formatDisplay() + " (範囲: " + info.getMinVolume() + "〜" + info.getMaxVolume() + ")\n"
                + "マスター検知: " + (settingsManager.isTriggerMasterEnabled() ? "ON" : "OFF") + "\n"
                + "固定音量復元: " + (settingsManager.isFixedVolumeLockEnabled() ? "ON" : "OFF") + "\n"
                + "無音・画面OFF互換: " + (settingsManager.isSilentKeepAliveEnabled() ? "ON" : "OFF") + "\n\n"
                + "【反応しない場合のチェック】\n"
                + "1. イヤホン操作でスマホ画面の音量バーが動くか確認してください。動かない場合（イヤホン内部独立音量型）、OSへ信号が送られない仕様のため検知できません。\n"
                + "2. Bluetooth端末では「開発者向けオプション → 絶対音量を無効にする」が OFF（絶対音量有効）であることを確認してください。\n"
                + "3. 誤反応・不安定な場合は「音量を固定値へ自動復元」を OFF にしてお試しください。\n"
                + "4. 無音時・画面OFF時に反応しない場合は「無音・画面OFF互換モード」を ON にしてください。";

        new MaterialAlertDialogBuilder(this)
                .setTitle("イヤホン検知チェック")
                .setMessage(message)
                .setPositiveButton("閉じる", null)
                .show();
    }

    private void updateTimerDisplay(int remainingSeconds, int totalSeconds) {
        int minutes = remainingSeconds / 60;
        int seconds = remainingSeconds % 60;
        String formatted = String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds);
        tvTimerDisplay.setText(formatted);
    }

    // ==========================================
    // TimerManager.TimerListener Callbacks
    // ==========================================
    @Override
    public void onTimerStarted(int totalSeconds) {
        syncTimerAndRecipeUI();
    }

    @Override
    public void onTimerTick(int remainingSeconds, int totalSeconds) {
        updateTimerDisplay(remainingSeconds, totalSeconds);
    }

    @Override
    public void onTimerStopped(int remainingSeconds) {
        syncTimerAndRecipeUI();
    }

    @Override
    public void onTimerFinished() {
        syncTimerAndRecipeUI();
        if (!recipeExecutionManager.isRecipeActive()) {
            Toast.makeText(this, "タイマーが終了しました", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onTimerStateChanged(TimerManager.TimerState newState) {
        syncTimerAndRecipeUI();
    }

    // ==========================================
    // RecipeExecutionManager.RecipeExecutionListener
    // ==========================================
    @Override
    public void onRecipeStarted(TrainingRecipe recipe) {
        syncTimerAndRecipeUI();
    }

    @Override
    public void onRecipeStepChanged(TrainingRecipe recipe, int stepIndex, TrainingStep currentStep, TrainingStep nextStep) {
        syncTimerAndRecipeUI();
    }

    @Override
    public void onRecipeCompleted(TrainingRecipe recipe) {
        syncTimerAndRecipeUI();
        new MaterialAlertDialogBuilder(this)
                .setTitle("メニュー完了")
                .setMessage("「" + recipe.getName() + "」の全種目・全セットが完了しました。")
                .setPositiveButton("OK", null)
                .show();
    }

    @Override
    public void onRecipeStopped() {
        syncTimerAndRecipeUI();
    }

    // ==========================================
    // TriggerManager.TriggerListener Callbacks
    // ==========================================
    @Override
    public void onTriggerEvent(TriggerEvent event) {
        refreshVerificationUI();
    }

    @Override
    public void onAudioOutputChanged(TriggerManager.AudioOutputInfo info) {
        updateAudioOutputStatusUI(info);
        updateMasterTriggerUI(settingsManager.isTriggerMasterEnabled());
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

        List<TriggerEvent> history = triggerManager.getEventHistory();
        StringBuilder sb = new StringBuilder();
        for (TriggerEvent ev : history) {
            sb.append(ev.toString()).append("\n");
        }
        if (history.isEmpty()) {
            sb.append(getString(R.string.log_console_ready)).append("\n");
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