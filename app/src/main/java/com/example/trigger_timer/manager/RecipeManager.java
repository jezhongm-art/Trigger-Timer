package com.example.trigger_timer.manager;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.example.trigger_timer.model.StepType;
import com.example.trigger_timer.model.TrainingRecipe;
import com.example.trigger_timer.model.TrainingStep;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.List;

public class RecipeManager {
    private static final String TAG = "RecipeManager";
    private static final String PREF_NAME = "training_recipes_pref";
    private static final String KEY_RECIPES_JSON = "recipes_json_list";
    private static final String KEY_SELECTED_RECIPE_ID = "selected_recipe_id";

    private static RecipeManager instance;
    private final Context appContext;
    private final SharedPreferences preferences;
    private final List<TrainingRecipe> recipes = new ArrayList<>();

    private RecipeManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.preferences = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        loadRecipes();
        if (recipes.isEmpty()) {
            initDefaultPresets();
        }
    }

    public static synchronized RecipeManager getInstance(Context context) {
        if (instance == null) {
            instance = new RecipeManager(context);
        }
        return instance;
    }

    public synchronized List<TrainingRecipe> getAllRecipes() {
        return new ArrayList<>(recipes);
    }

    public synchronized TrainingRecipe getRecipeById(String id) {
        if (id == null) return null;
        for (TrainingRecipe r : recipes) {
            if (id.equals(r.getId())) {
                return r;
            }
        }
        return null;
    }

    public synchronized void saveRecipe(TrainingRecipe recipe) {
        if (recipe == null) return;
        recipe.setUpdatedAt(System.currentTimeMillis());

        boolean updated = false;
        for (int i = 0; i < recipes.size(); i++) {
            if (recipes.get(i).getId().equals(recipe.getId())) {
                recipes.set(i, recipe);
                updated = true;
                break;
            }
        }
        if (!updated) {
            recipes.add(0, recipe);
        }
        persistRecipes();
    }

    public synchronized void deleteRecipe(String id) {
        if (id == null) return;
        TrainingRecipe toRemove = null;
        for (TrainingRecipe r : recipes) {
            if (id.equals(r.getId())) {
                toRemove = r;
                break;
            }
        }
        if (toRemove != null) {
            recipes.remove(toRemove);
            persistRecipes();
            if (id.equals(getSelectedRecipeId())) {
                setSelectedRecipeId(null);
            }
        }
    }

    public synchronized TrainingRecipe duplicateRecipe(String id) {
        TrainingRecipe original = getRecipeById(id);
        if (original != null) {
            TrainingRecipe copy = original.createDuplicate();
            recipes.add(0, copy);
            persistRecipes();
            return copy;
        }
        return null;
    }

    public synchronized String getSelectedRecipeId() {
        return preferences.getString(KEY_SELECTED_RECIPE_ID, null);
    }

    public synchronized void setSelectedRecipeId(String id) {
        preferences.edit().putString(KEY_SELECTED_RECIPE_ID, id).apply();
    }

    public synchronized TrainingRecipe getSelectedRecipe() {
        String id = getSelectedRecipeId();
        if (id != null) {
            return getRecipeById(id);
        }
        return null;
    }

    private synchronized void loadRecipes() {
        recipes.clear();
        String json = preferences.getString(KEY_RECIPES_JSON, null);
        if (json != null && !json.isEmpty()) {
            try {
                JSONArray arr = new JSONArray(json);
                for (int i = 0; i < arr.length(); i++) {
                    recipes.add(TrainingRecipe.fromJsonObject(arr.getJSONObject(i)));
                }
            } catch (JSONException e) {
                Log.e(TAG, "Failed to parse saved recipes JSON", e);
            }
        }
    }

    private synchronized void persistRecipes() {
        try {
            JSONArray arr = new JSONArray();
            for (TrainingRecipe r : recipes) {
                arr.put(r.toJsonObject());
            }
            preferences.edit().putString(KEY_RECIPES_JSON, arr.toString()).apply();
        } catch (JSONException e) {
            Log.e(TAG, "Failed to serialize recipes to JSON", e);
        }
    }

    /**
     * Initializes default preset recipes for the user on first launch.
     */
    private void initDefaultPresets() {
        // Preset 1: 懸垂 (3セット, 各2:00, 最後2:30)
        TrainingRecipe pullups = new TrainingRecipe("懸垂 (チンニング)", "広背筋と腕の自重トレーニング");
        List<TrainingStep> steps1 = new ArrayList<>();
        steps1.add(new TrainingStep(StepType.SET, 1, 0, "セット 1"));
        steps1.add(new TrainingStep(StepType.REST, 1, 120, "インターバル 2:00"));
        steps1.add(new TrainingStep(StepType.SET, 2, 0, "セット 2"));
        steps1.add(new TrainingStep(StepType.REST, 2, 120, "インターバル 2:00"));
        steps1.add(new TrainingStep(StepType.SET, 3, 0, "セット 3"));
        steps1.add(new TrainingStep(StepType.REST, 3, 150, "最終インターバル 2:30"));
        pullups.setSteps(steps1);
        recipes.add(pullups);

        // Preset 2: ベンチプレス (4セット, 各3:00)
        TrainingRecipe bench = new TrainingRecipe("ベンチプレス", "大胸筋のメイン種目 (高重量インターバル)");
        List<TrainingStep> steps2 = new ArrayList<>();
        for (int i = 1; i <= 4; i++) {
            steps2.add(new TrainingStep(StepType.SET, i, 0, "セット " + i));
            steps2.add(new TrainingStep(StepType.REST, i, 180, i == 4 ? "メニュー完了休憩 3:00" : "インターバル 3:00"));
        }
        bench.setSteps(steps2);
        recipes.add(bench);

        // Preset 3: スクワット (5セット, 各2:30)
        TrainingRecipe squat = new TrainingRecipe("スクワット", "下半身全体の強化メニュー");
        List<TrainingStep> steps3 = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            steps3.add(new TrainingStep(StepType.SET, i, 0, "セット " + i));
            steps3.add(new TrainingStep(StepType.REST, i, 150, i == 5 ? "終了休憩 2:30" : "インターバル 2:30"));
        }
        squat.setSteps(steps3);
        recipes.add(squat);

        persistRecipes();
    }
}
