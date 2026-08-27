package com.example.trigger_timer.ai;

import android.content.Context;

import com.example.trigger_timer.manager.RecipeManager;
import com.example.trigger_timer.model.Exercise;
import com.example.trigger_timer.model.ExerciseSetConfig;
import com.example.trigger_timer.model.TrainingRecipe;

import java.util.List;

/**
 * Extracts and provides the latest training recipe data from RecipeManager.
 */
public class RecipeContextProvider {

    private final Context appContext;
    private final RecipeManager recipeManager;

    public RecipeContextProvider(Context context) {
        this.appContext = context.getApplicationContext();
        this.recipeManager = RecipeManager.getInstance(appContext);
    }

    /**
     * Gets the currently active/selected recipe, or the first available recipe if none selected.
     */
    public TrainingRecipe getCurrentRecipe() {
        TrainingRecipe selected = recipeManager.getSelectedRecipe();
        if (selected != null) {
            return selected;
        }
        List<TrainingRecipe> all = recipeManager.getAllRecipes();
        return (all != null && !all.isEmpty()) ? all.get(0) : null;
    }

    /**
     * Gets all saved recipes.
     */
    public List<TrainingRecipe> getAllRecipes() {
        return recipeManager.getAllRecipes();
    }
}
