package com.example.trigger_timer.manager;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.example.trigger_timer.model.Exercise;
import com.example.trigger_timer.model.TrainingRecipe;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.List;

public class RecipeManager {
    private static final String TAG = "RecipeManager";
    private static final String PREF_NAME = "training_recipes_pref";
    private static final String KEY_RECIPES_JSON = "recipes_json_list_v2";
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

    public synchronized void reorderRecipes(List<TrainingRecipe> newOrder) {
        if (newOrder == null) return;
        recipes.clear();
        recipes.addAll(newOrder);
        persistRecipes();
        Log.d(TAG, "Reordered " + recipes.size() + " recipes and persisted");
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
        if (json == null || json.isEmpty()) {
            // Check legacy key
            json = preferences.getString("recipes_json_list", null);
        }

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
     * Initializes default preset routines based on multi-exercise structure.
     */
    private void initDefaultPresets() {
        // Preset 1: 上半身トレーニング
        TrainingRecipe upperBody = new TrainingRecipe("上半身トレーニング", "広背筋・腕を中心に実施");
        List<Exercise> exList1 = new ArrayList<>();
        exList1.add(new Exercise("懸垂 (チンニング)", 3, 120));
        exList1.add(new Exercise("ダンベルロウ", 3, 90));
        exList1.add(new Exercise("ハンドロー", 3, 90));
        exList1.add(new Exercise("アームカール", 3, 60));
        exList1.add(new Exercise("リバースカール", 2, 60));
        upperBody.setExercises(exList1);
        recipes.add(upperBody);

        // Preset 2: 胸・肩・三頭トレーニング
        TrainingRecipe chestShoulder = new TrainingRecipe("胸・肩・三頭トレーニング", "プッシュ系種目の高強度ルーティン");
        List<Exercise> exList2 = new ArrayList<>();
        exList2.add(new Exercise("ベンチプレス", 4, 180));
        exList2.add(new Exercise("インクラインダンベルプレス", 3, 120));
        exList2.add(new Exercise("サイドレイズ", 4, 90));
        exList2.add(new Exercise("トライセプスエクステンション", 3, 90));
        chestShoulder.setExercises(exList2);
        recipes.add(chestShoulder);

        // Preset 3: 下半身・体幹トレーニング
        TrainingRecipe lowerBody = new TrainingRecipe("下半身・体幹トレーニング", "脚全体の筋肥大と体幹強化");
        List<Exercise> exList3 = new ArrayList<>();
        exList3.add(new Exercise("スクワット", 5, 150));
        exList3.add(new Exercise("レッグプレス", 4, 120));
        exList3.add(new Exercise("カーフレイズ", 4, 60));
        exList3.add(new Exercise("プランク", 3, 60));
        lowerBody.setExercises(exList3);
        recipes.add(lowerBody);

        persistRecipes();
    }
}
