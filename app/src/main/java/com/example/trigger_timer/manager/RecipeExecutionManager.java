package com.example.trigger_timer.manager;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.example.trigger_timer.model.StepType;
import com.example.trigger_timer.model.TrainingRecipe;
import com.example.trigger_timer.model.TrainingStep;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public class RecipeExecutionManager implements TimerManager.TimerListener {
    private static final String TAG = "RecipeExecutionManager";

    public interface RecipeExecutionListener {
        void onRecipeStarted(TrainingRecipe recipe);
        void onRecipeStepChanged(TrainingRecipe recipe, int stepIndex, TrainingStep currentStep, TrainingStep nextStep);
        void onRecipeCompleted(TrainingRecipe recipe);
        void onRecipeStopped();
    }

    private static RecipeExecutionManager instance;
    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<RecipeExecutionListener> listeners = new CopyOnWriteArrayList<>();

    private Runnable pendingAutoAdvanceRunnable = null;
    private long lastUserActionTime = 0L;
    private static final long DEBOUNCE_INTERVAL_MS = 300L;

    private TrainingRecipe activeRecipe = null;
    private final List<TrainingStep> executionSteps = new ArrayList<>();
    private int currentStepIndex = -1;
    private boolean isRecipeActive = false;

    private RecipeExecutionManager(Context context) {
        this.appContext = context != null ? context.getApplicationContext() : null;
        TimerManager.getInstance(appContext).addListener(this);
    }

    public static synchronized RecipeExecutionManager getInstance(Context context) {
        if (instance == null) {
            instance = new RecipeExecutionManager(context);
        }
        return instance;
    }

    public void addListener(RecipeExecutionListener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(RecipeExecutionListener listener) {
        listeners.remove(listener);
    }

    public synchronized boolean isRecipeActive() {
        return isRecipeActive && activeRecipe != null && !executionSteps.isEmpty();
    }

    public synchronized TrainingRecipe getActiveRecipe() {
        return activeRecipe;
    }

    public synchronized int getCurrentStepIndex() {
        return currentStepIndex;
    }

    public synchronized TrainingStep getCurrentStep() {
        if (isRecipeActive && currentStepIndex >= 0 && currentStepIndex < executionSteps.size()) {
            return executionSteps.get(currentStepIndex);
        }
        return null;
    }

    public synchronized TrainingStep getNextStep() {
        if (isRecipeActive && (currentStepIndex + 1) < executionSteps.size()) {
            return executionSteps.get(currentStepIndex + 1);
        }
        return null;
    }

    /**
     * Starts execution of a training recipe routine from step 0.
     */
    public synchronized void startRecipe(TrainingRecipe recipe) {
        if (recipe == null || recipe.getExercises() == null || recipe.getExercises().isEmpty()) {
            Log.e(TAG, "Cannot start empty recipe routine");
            return;
        }

        cancelPendingAutoAdvance();
        this.lastUserActionTime = 0L;
        this.activeRecipe = recipe;
        this.executionSteps.clear();
        this.executionSteps.addAll(recipe.generateExecutionSteps());
        this.currentStepIndex = 0;
        this.isRecipeActive = true;

        Log.d(TAG, "Starting recipe routine: " + recipe.getName() + " with " + executionSteps.size() + " generated steps");

        notifyRecipeStarted(recipe);
        notifyStepChanged();

        // If the first step happens to be a REST step, start timer; otherwise wait in SET
        TrainingStep first = getCurrentStep();
        if (first != null && first.getType() == StepType.REST && first.getDurationSeconds() > 0) {
            TimerManager.getInstance(appContext).start(first.getDurationSeconds());
        }
    }

    /**
     * Completely stops and resets the active recipe routine.
     */
    public synchronized void stopRecipe() {
        if (!isRecipeActive) return;
        cancelPendingAutoAdvance();
        this.lastUserActionTime = 0L;
        isRecipeActive = false;
        activeRecipe = null;
        executionSteps.clear();
        currentStepIndex = -1;
        TimerManager.getInstance(appContext).stop();
        Log.d(TAG, "Recipe routine stopped.");
        notifyRecipeStopped();
    }

    public synchronized void resetDebounceForTesting() {
        this.lastUserActionTime = 0L;
    }

    private void cancelPendingAutoAdvance() {
        if (pendingAutoAdvanceRunnable != null) {
            mainHandler.removeCallbacks(pendingAutoAdvanceRunnable);
            pendingAutoAdvanceRunnable = null;
        }
    }

    /**
     * Restarts the currently active training step.
     */
    public synchronized void restartCurrentStep() {
        if (!isRecipeActive || activeRecipe == null) {
            TimerManager.getInstance(appContext).restart();
            return;
        }

        long now = System.currentTimeMillis();
        if (lastUserActionTime > 0 && (now - lastUserActionTime) < DEBOUNCE_INTERVAL_MS) {
            Log.d(TAG, "Debouncing rapid restart tap");
            return;
        }
        lastUserActionTime = now;

        cancelPendingAutoAdvance();

        TrainingStep current = getCurrentStep();
        if (current == null) return;

        Log.d(TAG, "Restarting current step: " + current.getTitle() + " (" + current.getType() + ")");

        if (current.getType() == StepType.REST) {
            int duration = current.getDurationSeconds();
            TimerManager.getInstance(appContext).restart(duration);
            notifyStepChanged();
        }
    }

    /**
     * Immediately skips the current step and advances to the next step or completes the recipe.
     * - In REST: skips the interval and directly enters the next SET.
     * - In SET: skips the current set AND its subsequent REST interval, jumping directly to the next SET.
     */
    public synchronized void skipCurrentStep() {
        if (!isRecipeActive || activeRecipe == null) {
            return;
        }

        long now = System.currentTimeMillis();
        if (lastUserActionTime > 0 && (now - lastUserActionTime) < DEBOUNCE_INTERVAL_MS) {
            Log.d(TAG, "Debouncing rapid skip tap");
            return;
        }
        lastUserActionTime = now;

        cancelPendingAutoAdvance();
        TimerManager.getInstance(appContext).stop();

        TrainingStep current = getCurrentStep();
        if (current == null) return;

        Log.d(TAG, "Skipping current step " + currentStepIndex + " of " + executionSteps.size() + " (" + current.getType() + ")");

        if (current.getType() == StepType.REST) {
            // In REST: skip interval and advance directly to next SET (or finish)
            advanceToNextStep();
        } else if (current.getType() == StepType.SET) {
            // In SET: skip this set and its following REST interval, advancing directly to next SET (or finish)
            int nextSetIndex = -1;
            for (int i = currentStepIndex + 1; i < executionSteps.size(); i++) {
                if (executionSteps.get(i).getType() == StepType.SET) {
                    nextSetIndex = i;
                    break;
                }
            }

            if (nextSetIndex >= 0) {
                currentStepIndex = nextSetIndex;
                Log.d(TAG, "Skipped SET+REST, jumping to step " + currentStepIndex + ": " + executionSteps.get(currentStepIndex).getTitle());
                notifyStepChanged();
            } else {
                // No more sets -> complete routine
                Log.d(TAG, "Skipped last set -> completing recipe");
                TrainingRecipe finishedRecipe = activeRecipe;
                isRecipeActive = false;
                activeRecipe = null;
                executionSteps.clear();
                currentStepIndex = -1;
                notifyRecipeCompleted(finishedRecipe);
            }
        }
    }

    /**
     * Handles earphone / system Volume UP action during recipe mode:
     * - If in SET (active workout set): completes the set and immediately launches the REST interval timer!
     * - If in REST (timer interval): resumes timer if paused.
     */
    public synchronized void handleVolumeUpTrigger() {
        if (!isRecipeActive || activeRecipe == null) return;

        TrainingStep current = getCurrentStep();
        if (current == null) return;

        Log.d(TAG, "handleVolumeUpTrigger in recipe mode, current: " + current.getTitle() + " (" + current.getType() + ")");

        if (current.getType() == StepType.SET) {
            // User finished this set -> Advance to next REST interval step
            advanceToNextStep();
        } else if (current.getType() == StepType.REST) {
            TimerManager timerManager = TimerManager.getInstance(appContext);
            if (!timerManager.isRunning() && timerManager.getState() != TimerManager.TimerState.FINISHING) {
                timerManager.start(timerManager.getRemainingSeconds() > 0 ? timerManager.getRemainingSeconds() : current.getDurationSeconds());
            }
        }
    }

    /**
     * Handles earphone / system Volume DOWN action during recipe mode:
     * - Stops current countdown timer if active.
     */
    public synchronized void handleVolumeDownTrigger() {
        if (!isRecipeActive) return;
        TimerManager.getInstance(appContext).stop();
    }

    /**
     * Manually advances to the next step.
     */
    public synchronized void advanceToNextStep() {
        if (!isRecipeActive || activeRecipe == null) return;

        cancelPendingAutoAdvance();
        currentStepIndex++;
        if (currentStepIndex >= executionSteps.size()) {
            // Completed entire recipe routine!
            Log.d(TAG, "All steps in routine finished!");
            TrainingRecipe finishedRecipe = activeRecipe;
            isRecipeActive = false;
            activeRecipe = null;
            executionSteps.clear();
            currentStepIndex = -1;
            notifyRecipeCompleted(finishedRecipe);
            return;
        }

        TrainingStep next = getCurrentStep();
        Log.d(TAG, "Advanced to step " + currentStepIndex + ": " + (next != null ? next.getTitle() : "null"));
        notifyStepChanged();

        if (next != null && next.getType() == StepType.REST && next.getDurationSeconds() > 0) {
            // Start the interval timer for this REST step
            TimerManager.getInstance(appContext).start(next.getDurationSeconds());
        }
    }

    // ========================================================
    // TimerManager.TimerListener Callbacks
    // ========================================================
    @Override
    public void onTimerStarted(int totalSeconds) {}

    @Override
    public void onTimerTick(int remainingSeconds, int totalSeconds) {}

    @Override
    public void onTimerStopped(int remainingSeconds) {}

    @Override
    public void onTimerFinished() {
        // When interval timer reaches 00:00, automatically advance to next step (SET)
        cancelPendingAutoAdvance();
        pendingAutoAdvanceRunnable = () -> {
            synchronized (RecipeExecutionManager.this) {
                pendingAutoAdvanceRunnable = null;
                if (isRecipeActive && activeRecipe != null) {
                    TrainingStep current = getCurrentStep();
                    if (current != null && current.getType() == StepType.REST) {
                        Log.d(TAG, "Rest step finished -> Advancing to next set");
                        advanceToNextStep();
                    }
                }
            }
        };
        mainHandler.postDelayed(pendingAutoAdvanceRunnable, 1200); // Allow completion tone and audio ducking restoration to complete
    }

    @Override
    public void onTimerStateChanged(TimerManager.TimerState newState) {}

    // ========================================================
    // Notifications
    // ========================================================
    private void notifyRecipeStarted(TrainingRecipe recipe) {
        for (RecipeExecutionListener l : listeners) {
            l.onRecipeStarted(recipe);
        }
    }

    private void notifyStepChanged() {
        TrainingStep current = getCurrentStep();
        TrainingStep next = getNextStep();
        for (RecipeExecutionListener l : listeners) {
            l.onRecipeStepChanged(activeRecipe, currentStepIndex, current, next);
        }
    }

    private void notifyRecipeCompleted(TrainingRecipe recipe) {
        for (RecipeExecutionListener l : listeners) {
            l.onRecipeCompleted(recipe);
        }
    }

    private void notifyRecipeStopped() {
        for (RecipeExecutionListener l : listeners) {
            l.onRecipeStopped();
        }
    }
}
