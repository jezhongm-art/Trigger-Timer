package com.example.trigger_timer;

import com.example.trigger_timer.manager.RecipeExecutionManager;
import com.example.trigger_timer.manager.TimerManager;
import com.example.trigger_timer.model.Exercise;
import com.example.trigger_timer.model.StepType;
import com.example.trigger_timer.model.TrainingRecipe;
import com.example.trigger_timer.model.TrainingStep;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class TimerExecutionUnitTest {

    private TimerManager timerManager;
    private RecipeExecutionManager recipeExecutionManager;

    @Before
    public void setUp() {
        timerManager = TimerManager.getInstance(null);
        recipeExecutionManager = RecipeExecutionManager.getInstance(null);

        // Reset state before each test
        recipeExecutionManager.stopRecipe();
        timerManager.reset();
    }

    private TrainingRecipe createSampleRecipe() {
        TrainingRecipe recipe = new TrainingRecipe("テストレシピ", "説明");
        List<Exercise> exercises = new ArrayList<>();

        Exercise ex1 = new Exercise("スクワット", 2, 30);
        exercises.add(ex1);

        recipe.setExercises(exercises);
        return recipe;
    }

    @Test
    public void testStandaloneTimerRestartResetsRemainingTime() {
        timerManager.start(60);
        assertTrue(timerManager.isRunning());
        assertEquals(60, timerManager.getRemainingSeconds());

        // Restart standalone timer -> sets to initial seconds and pauses (STOPPED / waiting for start)
        timerManager.restart();
        assertFalse(timerManager.isRunning());
        assertEquals(TimerManager.TimerState.STOPPED, timerManager.getState());
        assertEquals(60, timerManager.getRemainingSeconds());
    }

    @Test
    public void testStandaloneTimerRestartPreservesStoppedState() {
        timerManager.start(45);
        timerManager.stop();
        assertFalse(timerManager.isRunning());

        // Restart while stopped should reset remaining time to 45 and stay stopped
        timerManager.restart();
        assertFalse(timerManager.isRunning());
        assertEquals(45, timerManager.getRemainingSeconds());
    }

    @Test
    public void testRecipeRestartPreservesStepIndexAndResetsDuration() {
        TrainingRecipe recipe = createSampleRecipe();
        recipeExecutionManager.startRecipe(recipe);

        // Step 0 is SET
        assertEquals(0, recipeExecutionManager.getCurrentStepIndex());
        TrainingStep step0 = recipeExecutionManager.getCurrentStep();
        assertNotNull(step0);
        assertEquals(StepType.SET, step0.getType());

        // Restart SET step
        recipeExecutionManager.resetDebounceForTesting();
        recipeExecutionManager.restartCurrentStep();
        assertEquals(0, recipeExecutionManager.getCurrentStepIndex());
        assertEquals(StepType.SET, recipeExecutionManager.getCurrentStep().getType());

        // Advance to REST step (Step 1)
        recipeExecutionManager.resetDebounceForTesting();
        recipeExecutionManager.advanceToNextStep();
        assertEquals(1, recipeExecutionManager.getCurrentStepIndex());
        TrainingStep step1 = recipeExecutionManager.getCurrentStep();
        assertNotNull(step1);
        assertEquals(StepType.REST, step1.getType());
        assertEquals(30, step1.getDurationSeconds());

        // Restart REST step
        recipeExecutionManager.resetDebounceForTesting();
        recipeExecutionManager.restartCurrentStep();
        assertEquals(1, recipeExecutionManager.getCurrentStepIndex());
        assertEquals(30, timerManager.getRemainingSeconds());
    }

    @Test
    public void testRecipeSkipAdvancesToNextStep() {
        TrainingRecipe recipe = createSampleRecipe();
        recipeExecutionManager.startRecipe(recipe);

        // Step 0: SET 1
        assertEquals(0, recipeExecutionManager.getCurrentStepIndex());
        assertEquals(StepType.SET, recipeExecutionManager.getCurrentStep().getType());

        // Skip in SET -> Skips SET 1 and subsequent REST 1, advancing directly to Step 2: SET 2
        recipeExecutionManager.resetDebounceForTesting();
        recipeExecutionManager.skipCurrentStep();
        assertEquals(2, recipeExecutionManager.getCurrentStepIndex());
        assertEquals(StepType.SET, recipeExecutionManager.getCurrentStep().getType());

        // Advance to Step 3: REST 2
        recipeExecutionManager.resetDebounceForTesting();
        recipeExecutionManager.advanceToNextStep();
        assertEquals(3, recipeExecutionManager.getCurrentStepIndex());
        assertEquals(StepType.REST, recipeExecutionManager.getCurrentStep().getType());

        // Skip in REST 2 -> Final step skipped, recipe completed
        recipeExecutionManager.resetDebounceForTesting();
        recipeExecutionManager.skipCurrentStep();
        assertFalse(recipeExecutionManager.isRecipeActive());
        assertNull(recipeExecutionManager.getCurrentStep());
    }

    @Test
    public void testRecipeSkipOnFinalStepCompletesSessionCleanly() {
        TrainingRecipe recipe = createSampleRecipe();
        recipeExecutionManager.startRecipe(recipe);

        List<TrainingStep> steps = recipe.generateExecutionSteps();
        int totalSteps = steps.size(); // Exercise with 2 sets generates: SET 1, REST 1, SET 2, REST 2 (4 steps total)
        assertEquals(4, totalSteps);

        AtomicBoolean completedCalled = new AtomicBoolean(false);
        recipeExecutionManager.addListener(new RecipeExecutionManager.RecipeExecutionListener() {
            @Override
            public void onRecipeStarted(TrainingRecipe r) {}

            @Override
            public void onRecipeStepChanged(TrainingRecipe r, int stepIndex, TrainingStep currentStep, TrainingStep nextStep) {}

            @Override
            public void onRecipeCompleted(TrainingRecipe r) {
                completedCalled.set(true);
            }

            @Override
            public void onRecipeStopped() {}
        });

        // Skip step 0 (SET 1) -> jumps directly to step 2 (SET 2)
        recipeExecutionManager.resetDebounceForTesting();
        recipeExecutionManager.skipCurrentStep();
        assertEquals(2, recipeExecutionManager.getCurrentStepIndex());

        // Skip step 2 (final SET 2) -> completes session cleanly
        recipeExecutionManager.resetDebounceForTesting();
        recipeExecutionManager.skipCurrentStep();

        assertFalse(recipeExecutionManager.isRecipeActive());
        assertNull(recipeExecutionManager.getCurrentStep());
        assertTrue(completedCalled.get());
    }

    @Test
    public void testStopButtonIndependenceAndNoRegression() {
        TrainingRecipe recipe = createSampleRecipe();
        recipeExecutionManager.startRecipe(recipe);

        // Advance to REST
        recipeExecutionManager.advanceToNextStep();
        assertTrue(timerManager.isRunning());

        // Stop timer
        timerManager.stop();
        assertFalse(timerManager.isRunning());
        assertEquals(TimerManager.TimerState.STOPPED, timerManager.getState());

        // Stop recipe entirely
        recipeExecutionManager.stopRecipe();
        assertFalse(recipeExecutionManager.isRecipeActive());
    }
}
