package com.example.trigger_timer;

import com.example.trigger_timer.manager.RecipeExecutionManager;
import com.example.trigger_timer.manager.TimerManager;
import com.example.trigger_timer.model.Exercise;
import com.example.trigger_timer.model.StepType;
import com.example.trigger_timer.model.TrainingRecipe;
import com.example.trigger_timer.model.TrainingStep;

import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying:
 * 1. TimerManager restart resets duration to initial seconds and sets state to STOPPED without auto-countdown.
 * 2. RecipeExecutionManager restartCurrentStep in REST resets interval to start-waiting state.
 * 3. RecipeExecutionManager skipCurrentStep in REST advances directly to next SET.
 * 4. RecipeExecutionManager skipCurrentStep in SET skips SET and its REST interval, jumping to next SET.
 * 5. RecipeExecutionManager skipCurrentStep on final SET completes routine.
 */
public class RecipeTimerRestartSkipUnitTest {

    private TimerManager timerManager;
    private RecipeExecutionManager recipeManager;

    @Before
    public void setUp() {
        timerManager = TimerManager.getInstance(null);
        timerManager.reset();
        recipeManager = RecipeExecutionManager.getInstance(null);
        recipeManager.stopRecipe();
        recipeManager.resetDebounceForTesting();
    }

    private TrainingRecipe createTestRecipe() {
        TrainingRecipe r = new TrainingRecipe();
        r.setName("テストメニュー");
        r.setDescription("テスト用");
        Exercise ex1 = new Exercise("種目1", 2, 120); // 2 sets, 120s interval
        Exercise ex2 = new Exercise("種目2", 1, 90);  // 1 set, 90s interval
        r.setExercises(Arrays.asList(ex1, ex2));
        return r;
    }

    @Test
    public void testTimerManagerRestartStopsAndResetsToInitialSeconds() {
        // Start a 60-second timer
        timerManager.start(60);
        assertTrue(timerManager.isRunning());
        assertEquals(TimerManager.TimerState.RUNNING, timerManager.getState());

        // Restart timer
        timerManager.restart(60);

        // Verify timer is NOT running and state is STOPPED (waiting for user start)
        assertFalse("Timer must not be running after restart", timerManager.isRunning());
        assertEquals(TimerManager.TimerState.STOPPED, timerManager.getState());
        assertEquals(60, timerManager.getTotalSeconds());
        assertEquals(60, timerManager.getRemainingSeconds());
    }

    @Test
    public void testRecipeRestartInRestStepResetsToInitialIntervalSeconds() {
        TrainingRecipe recipe = createTestRecipe();
        recipeManager.startRecipe(recipe);

        // Step 0: SET 1
        assertEquals(0, recipeManager.getCurrentStepIndex());
        assertEquals(StepType.SET, recipeManager.getCurrentStep().getType());

        // Advance to Step 1: REST (interval 120s)
        recipeManager.advanceToNextStep();
        assertEquals(1, recipeManager.getCurrentStepIndex());
        TrainingStep restStep = recipeManager.getCurrentStep();
        assertEquals(StepType.REST, restStep.getType());
        assertEquals(120, restStep.getDurationSeconds());

        // Restart current step
        recipeManager.restartCurrentStep();

        // Timer must be STOPPED and remaining time must be 120s
        assertFalse(timerManager.isRunning());
        assertEquals(TimerManager.TimerState.STOPPED, timerManager.getState());
        assertEquals(120, timerManager.getRemainingSeconds());
        assertEquals(120, timerManager.getTotalSeconds());
    }

    @Test
    public void testRecipeSkipInRestStepAdvancesToNextSet() {
        TrainingRecipe recipe = createTestRecipe();
        recipeManager.startRecipe(recipe);

        // Advance to Step 1: REST
        recipeManager.advanceToNextStep();
        assertEquals(1, recipeManager.getCurrentStepIndex());
        assertEquals(StepType.REST, recipeManager.getCurrentStep().getType());

        // Skip in REST
        recipeManager.skipCurrentStep();

        // Must advance directly to Step 2: SET 2 of exercise 1
        assertEquals(2, recipeManager.getCurrentStepIndex());
        TrainingStep nextStep = recipeManager.getCurrentStep();
        assertNotNull(nextStep);
        assertEquals(StepType.SET, nextStep.getType());
        assertEquals("種目1", nextStep.getExerciseName());
        assertEquals(2, nextStep.getSetNumber());
    }

    @Test
    public void testRecipeSkipInSetStepSkipsSetAndRestDirectlyToNextSet() {
        TrainingRecipe recipe = createTestRecipe();
        recipeManager.startRecipe(recipe);

        // Step 0: SET 1 of exercise 1
        assertEquals(0, recipeManager.getCurrentStepIndex());
        assertEquals(StepType.SET, recipeManager.getCurrentStep().getType());

        // Skip while in SET 1 -> must skip SET 1 AND its 120s interval, jumping directly to SET 2 (Step 2)!
        recipeManager.skipCurrentStep();

        assertEquals(2, recipeManager.getCurrentStepIndex());
        TrainingStep targetStep = recipeManager.getCurrentStep();
        assertNotNull(targetStep);
        assertEquals(StepType.SET, targetStep.getType());
        assertEquals("種目1", targetStep.getExerciseName());
        assertEquals(2, targetStep.getSetNumber());
    }

    @Test
    public void testRecipeSkipOnFinalSetCompletesRecipe() {
        TrainingRecipe recipe = createTestRecipe();
        recipeManager.startRecipe(recipe);

        // Jump to Step 4: SET 1 of exercise 2 (the final set)
        // Step 0: ex1 set 1
        // Step 1: ex1 rest 1
        // Step 2: ex1 set 2
        // Step 3: ex1 rest 2
        // Step 4: ex2 set 1 (final set)
        // Step 5: ex2 rest 1
        for (int i = 0; i < 4; i++) {
            recipeManager.advanceToNextStep();
        }

        assertEquals(4, recipeManager.getCurrentStepIndex());
        assertEquals("種目2", recipeManager.getCurrentStep().getExerciseName());
        assertEquals(StepType.SET, recipeManager.getCurrentStep().getType());

        AtomicBoolean completed = new AtomicBoolean(false);
        recipeManager.addListener(new RecipeExecutionManager.RecipeExecutionListener() {
            @Override
            public void onRecipeStarted(TrainingRecipe recipe) {}
            @Override
            public void onRecipeStepChanged(TrainingRecipe recipe, int stepIndex, TrainingStep currentStep, TrainingStep nextStep) {}
            @Override
            public void onRecipeCompleted(TrainingRecipe recipe) {
                completed.set(true);
            }
            @Override
            public void onRecipeStopped() {}
        });

        // Skip final SET -> completes recipe
        recipeManager.skipCurrentStep();

        assertTrue("Recipe should be marked completed", completed.get());
        assertFalse(recipeManager.isRecipeActive());
        assertNull(recipeManager.getCurrentStep());
    }
}
