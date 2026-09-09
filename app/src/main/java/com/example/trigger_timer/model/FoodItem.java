package com.example.trigger_timer.model;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.UUID;

/**
 * Model representing an individual food item contained in a meal.
 */
public class FoodItem {

    private final String id;
    private String mealId;
    private String name;
    private String portion;
    private Double calories;
    private Double protein;
    private Double fat;
    private Double carbohydrates;

    public FoodItem(String name, String portion, Double calories, Double protein, Double fat, Double carbohydrates) {
        this(UUID.randomUUID().toString(), null, name, portion, calories, protein, fat, carbohydrates);
    }

    public FoodItem(String id, String mealId, String name, String portion,
                    Double calories, Double protein, Double fat, Double carbohydrates) {
        this.id = (id != null && !id.trim().isEmpty()) ? id : UUID.randomUUID().toString();
        this.mealId = mealId;
        this.name = (name != null && !name.trim().isEmpty()) ? name.trim() : "食品";
        this.portion = portion != null ? portion.trim() : "";
        this.calories = calories;
        this.protein = protein;
        this.fat = fat;
        this.carbohydrates = carbohydrates;
    }

    public String getId() {
        return id;
    }

    public String getMealId() {
        return mealId;
    }

    public void setMealId(String mealId) {
        this.mealId = mealId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = (name != null && !name.trim().isEmpty()) ? name.trim() : "食品";
    }

    public String getPortion() {
        return portion;
    }

    public void setPortion(String portion) {
        this.portion = portion != null ? portion.trim() : "";
    }

    public Double getCalories() {
        return calories;
    }

    public void setCalories(Double calories) {
        this.calories = calories;
    }

    public Double getProtein() {
        return protein;
    }

    public void setProtein(Double protein) {
        this.protein = protein;
    }

    public Double getFat() {
        return fat;
    }

    public void setFat(Double fat) {
        this.fat = fat;
    }

    public Double getCarbohydrates() {
        return carbohydrates;
    }

    public void setCarbohydrates(Double carbohydrates) {
        this.carbohydrates = carbohydrates;
    }

    public JSONObject toJsonObject() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("id", id);
        if (mealId != null) obj.put("mealId", mealId);
        obj.put("name", name);
        obj.put("portion", portion);
        if (calories != null) obj.put("calories", calories);
        if (protein != null) obj.put("protein", protein);
        if (fat != null) obj.put("fat", fat);
        if (carbohydrates != null) obj.put("carbohydrates", carbohydrates);
        return obj;
    }

    public static FoodItem fromJsonObject(JSONObject obj) {
        if (obj == null) return null;
        String id = obj.optString("id", UUID.randomUUID().toString());
        String mealId = obj.optString("mealId", null);
        String name = obj.optString("name", "食品");
        String portion = obj.optString("portion", "");

        Double calories = obj.has("calories") && !obj.isNull("calories") ? obj.optDouble("calories") : null;
        Double protein = obj.has("protein") && !obj.isNull("protein") ? obj.optDouble("protein") : null;
        Double fat = obj.has("fat") && !obj.isNull("fat") ? obj.optDouble("fat") : null;
        Double carbs = obj.has("carbohydrates") && !obj.isNull("carbohydrates") ? obj.optDouble("carbohydrates") : null;

        return new FoodItem(id, mealId, name, portion, calories, protein, fat, carbs);
    }
}
