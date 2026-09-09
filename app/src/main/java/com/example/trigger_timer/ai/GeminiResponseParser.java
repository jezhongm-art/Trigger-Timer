package com.example.trigger_timer.ai;

import android.util.Log;

import com.example.trigger_timer.model.Exercise;
import com.example.trigger_timer.model.ExerciseSetConfig;
import com.example.trigger_timer.model.TrainingRecipe;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Parses Gemini response into either a standard chat message or an AI-generated TrainingRecipe.
 * For normal chat in Gemini 3.8 Flash, responses are plain text directly.
 * For recipe generation requests, responses are Structured Output JSON.
 */
public class GeminiResponseParser {
    private static final String TAG = "GeminiResponseParser";
    public static final String ACTION_ANALYZE_MEAL = ParsedResponse.ACTION_ANALYZE_MEAL;

    public static class ParsedResponse {
        public static final String ACTION_CHAT = "chat";
        public static final String ACTION_CREATE_RECIPE = "create_recipe";
        public static final String ACTION_ANALYZE_MEAL = "analyze_meal";

        private final String action;
        private final String messageText;
        private final TrainingRecipe proposedRecipe;
        private final com.example.trigger_timer.model.MealRecord proposedMealRecord;
        private final String validationError;

        public ParsedResponse(String action, String messageText, TrainingRecipe proposedRecipe, String validationError) {
            this(action, messageText, proposedRecipe, null, validationError);
        }

        public ParsedResponse(String action, String messageText, TrainingRecipe proposedRecipe,
                              com.example.trigger_timer.model.MealRecord proposedMealRecord, String validationError) {
            this.action = action;
            this.messageText = messageText;
            this.proposedRecipe = proposedRecipe;
            this.proposedMealRecord = proposedMealRecord;
            this.validationError = validationError;
        }

        public String getAction() {
            return action;
        }

        public String getMessageText() {
            return messageText;
        }

        public TrainingRecipe getProposedRecipe() {
            return proposedRecipe;
        }

        public boolean hasProposedRecipe() {
            return ACTION_CREATE_RECIPE.equals(action) && proposedRecipe != null && validationError == null;
        }

        public com.example.trigger_timer.model.MealRecord getProposedMealRecord() {
            return proposedMealRecord;
        }

        public boolean hasProposedMealRecord() {
            return ACTION_ANALYZE_MEAL.equals(action) && proposedMealRecord != null && validationError == null;
        }

        public String getValidationError() {
            return validationError;
        }
    }

    /**
     * Parses raw response string from Gemini into ParsedResponse.
     */
    public static ParsedResponse parse(String rawText) {
        if (rawText == null || rawText.trim().isEmpty()) {
            return new ParsedResponse(ParsedResponse.ACTION_CHAT, "", null, null);
        }

        String cleanText = rawText.trim();
        if (cleanText.startsWith("```json")) {
            cleanText = cleanText.substring(7);
        } else if (cleanText.startsWith("```")) {
            cleanText = cleanText.substring(3);
        }
        if (cleanText.endsWith("```")) {
            cleanText = cleanText.substring(0, cleanText.length() - 3);
        }
        cleanText = cleanText.trim();

        // 1. Direct JSON parse attempt (if response starts with JSON object)
        if (cleanText.startsWith("{") && cleanText.endsWith("}")) {
            ParsedResponse directResult = tryParseJson(cleanText, rawText);
            if (directResult != null) {
                return directResult;
            }
        }

        // 2. Fallback: Extract innermost or outer '{' ... '}' if surrounding text exists
        int firstBrace = cleanText.indexOf('{');
        int lastBrace = cleanText.lastIndexOf('}');
        if (firstBrace >= 0 && lastBrace > firstBrace) {
            String extractedJson = cleanText.substring(firstBrace, lastBrace + 1);
            ParsedResponse fallbackResult = tryParseJson(extractedJson, rawText);
            if (fallbackResult != null) {
                return fallbackResult;
            }
        }

        // 3. Default: Normal plain text chat response
        return new ParsedResponse(ParsedResponse.ACTION_CHAT, rawText.trim(), null, null);
    }

    private static ParsedResponse tryParseJson(String jsonCandidate, String fallbackRawText) {
        try {
            JSONObject root = new JSONObject(jsonCandidate);
            String action = root.optString("action", "");
            String message = root.optString("message", root.optString("reply", ""));

            // 1. Meal record structure check
            if (ParsedResponse.ACTION_ANALYZE_MEAL.equals(action) || root.has("meal") || (root.has("foodItems") && root.has("calories"))) {
                if (root.has("meal") && !root.isNull("meal")) {
                    JSONObject mealJson = root.optJSONObject("meal");
                    if (mealJson != null) {
                        com.example.trigger_timer.model.MealRecord meal = parseMealJson(mealJson);
                        if (meal != null) {
                            return new ParsedResponse(ParsedResponse.ACTION_ANALYZE_MEAL, message, null, meal, null);
                        }
                    }
                } else if (!root.has("meal") && (root.has("foodItems") || root.has("calories"))) {
                    com.example.trigger_timer.model.MealRecord meal = parseMealJson(root);
                    if (meal != null) {
                        return new ParsedResponse(ParsedResponse.ACTION_ANALYZE_MEAL, message, null, meal, null);
                    }
                }
            }

            // 2. Recipe structure check
            if (ParsedResponse.ACTION_CREATE_RECIPE.equals(action) || root.has("recipe") || (root.has("exercises") && root.has("name"))) {
                JSONObject recipeJson = root.has("recipe") ? root.getJSONObject("recipe") : root;
                TrainingRecipe recipe = parseRecipeJson(recipeJson);
                RecipeGenerationValidator.ValidationResult valResult = RecipeGenerationValidator.validate(recipe);
                if (valResult.isValid()) {
                    return new ParsedResponse(ParsedResponse.ACTION_CREATE_RECIPE, message, recipe, null);
                } else {
                    Log.w(TAG, "AI generated recipe validation failed: " + valResult.getErrorMessage());
                    return new ParsedResponse(ParsedResponse.ACTION_CREATE_RECIPE, message, null, valResult.getErrorMessage());
                }
            }

            // 3. Fallback message inside JSON
            if (!message.isEmpty()) {
                return new ParsedResponse(ParsedResponse.ACTION_CHAT, message, null, null);
            }
            return null;
        } catch (Exception e) {
            return null; // Not valid JSON
        }
    }

    private static com.example.trigger_timer.model.MealRecord parseMealJson(JSONObject obj) {
        try {
            String name = obj.optString("name", "食事");
            String typeStr = obj.optString("mealType", obj.optString("meal_type", "OTHER"));
            com.example.trigger_timer.model.MealType mealType = com.example.trigger_timer.model.MealType.fromString(typeStr);
            String note = obj.optString("note", "");

            Double calories = obj.has("calories") && !obj.isNull("calories") ? obj.optDouble("calories") : null;
            Double protein = obj.has("protein") && !obj.isNull("protein") ? obj.optDouble("protein") : null;
            Double fat = obj.has("fat") && !obj.isNull("fat") ? obj.optDouble("fat") : null;
            Double carbs = obj.has("carbohydrates") && !obj.isNull("carbohydrates") ? obj.optDouble("carbohydrates")
                    : (obj.has("carbs") && !obj.isNull("carbs") ? obj.optDouble("carbs") : null);
            Double fiber = obj.has("fiber") && !obj.isNull("fiber") ? obj.optDouble("fiber") : null;
            Double sugar = obj.has("sugar") && !obj.isNull("sugar") ? obj.optDouble("sugar") : null;
            Double salt = obj.has("salt") && !obj.isNull("salt") ? obj.optDouble("salt") : null;

            String estNote = obj.optString("estimationNote", obj.optString("note", "AIによる推定値です。"));
            String sourceType = obj.optString("sourceType", obj.optString("source_type", "AI_ESTIMATE"));

            com.example.trigger_timer.model.MealRecord record = new com.example.trigger_timer.model.MealRecord();
            record.setName(name);
            record.setMealType(mealType);
            record.setNote(note);
            record.setCalories(calories);
            record.setProtein(protein);
            record.setFat(fat);
            record.setCarbohydrates(carbs);
            record.setFiber(fiber);
            record.setSugar(sugar);
            record.setSalt(salt);
            record.setEstimationNote(estNote);
            record.setSourceType(sourceType);

            // Check if dateString is specified (e.g. YYYY-MM-DD)
            String dateStr = obj.optString("dateString", obj.optString("date", null));
            if (dateStr != null && dateStr.matches("^\\d{4}-\\d{2}-\\d{2}$")) {
                record.setDateString(dateStr);
            }

            JSONArray arr = null;
            if (obj.has("foodItems")) {
                arr = obj.optJSONArray("foodItems");
            } else if (obj.has("foods")) {
                arr = obj.optJSONArray("foods");
            }

            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject itemObj = arr.getJSONObject(i);
                    String itemName = itemObj.optString("name", "食品");
                    String portion = itemObj.optString("portion", "");
                    Double itemCal = itemObj.has("calories") && !itemObj.isNull("calories") ? itemObj.optDouble("calories") : null;
                    Double itemP = itemObj.has("protein") && !itemObj.isNull("protein") ? itemObj.optDouble("protein") : null;
                    Double itemF = itemObj.has("fat") && !itemObj.isNull("fat") ? itemObj.optDouble("fat") : null;
                    Double itemC = itemObj.has("carbohydrates") && !itemObj.isNull("carbohydrates") ? itemObj.optDouble("carbohydrates")
                            : (itemObj.has("carbs") && !itemObj.isNull("carbs") ? itemObj.optDouble("carbs") : null);
                    record.addFoodItem(new com.example.trigger_timer.model.FoodItem(itemName, portion, itemCal, itemP, itemF, itemC));
                }
            }

            // If totals are missing but items are present, recalculate totals
            if (record.getCalories() == null && !record.getFoodItems().isEmpty()) {
                record.recalculateTotals();
            }

            return record;
        } catch (Exception e) {
            Log.e(TAG, "Error parsing meal JSON", e);
            return null;
        }
    }

    private static TrainingRecipe parseRecipeJson(JSONObject obj) throws Exception {
        TrainingRecipe recipe = new TrainingRecipe();
        recipe.setName(obj.optString("name", "新規レシピ"));
        recipe.setDescription(obj.optString("description", "AI生成トレーニングレシピ"));

        List<Exercise> exercises = new ArrayList<>();
        if (obj.has("exercises")) {
            JSONArray exArr = obj.getJSONArray("exercises");
            for (int i = 0; i < exArr.length(); i++) {
                JSONObject exObj = exArr.getJSONObject(i);
                String exName = exObj.optString("name", "種目 " + (i + 1));

                List<ExerciseSetConfig> setConfigs = new ArrayList<>();
                if (exObj.has("sets")) {
                    JSONArray setArr = exObj.getJSONArray("sets");
                    for (int s = 0; s < setArr.length(); s++) {
                        JSONObject sObj = setArr.getJSONObject(s);
                        int setNum = sObj.optInt("setNumber", s + 1);
                        int intervalSec = sObj.optInt("intervalAfterSeconds", 90);
                        setConfigs.add(new ExerciseSetConfig(setNum, intervalSec));
                    }
                } else {
                    int setCount = exObj.optInt("setCount", 3);
                    int intervalSec = exObj.optInt("intervalAfterSeconds", 90);
                    for (int s = 1; s <= setCount; s++) {
                        setConfigs.add(new ExerciseSetConfig(s, intervalSec));
                    }
                }

                Exercise ex = new Exercise(exName, setConfigs);
                exercises.add(ex);
            }
        }
        recipe.setExercises(exercises);
        return recipe;
    }
}
