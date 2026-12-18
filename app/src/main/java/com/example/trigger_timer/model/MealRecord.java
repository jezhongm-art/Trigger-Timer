package com.example.trigger_timer.model;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Model representing a recorded meal with nutritional estimates or user-edited values.
 * Extensible for future metrics (body weight, water intake, etc.).
 */
public class MealRecord {

    private final String id;
    private String dateString;       // Format: YYYY-MM-DD
    private long timestampMs;        // Epoch millis
    private MealType mealType;
    private String name;
    private String note;

    // Macro & Micro nutrients (null represents unknown / not calculated)
    private Double calories;
    private Double protein;
    private Double fat;
    private Double carbohydrates;
    private Double fiber;
    private Double sugar;
    private Double salt;

    private String estimationNote;
    private String sourceType; // e.g., "AI_ESTIMATE", "OFFICIAL_PRODUCT_INFO", "USER_PROVIDED", "PHOTO_ESTIMATE"
    private boolean isUserModified;

    private final List<FoodItem> foodItems = new ArrayList<>();

    public MealRecord() {
        this.id = UUID.randomUUID().toString();
        this.timestampMs = System.currentTimeMillis();
        this.dateString = formatDateString(timestampMs);
        this.mealType = MealType.OTHER;
        this.name = "食事";
        this.estimationNote = "AIによる推定値です。";
        this.sourceType = "AI_ESTIMATE";
        this.isUserModified = false;
    }

    public MealRecord(String dateString, long timestampMs, MealType mealType) {
        this.id = UUID.randomUUID().toString();
        this.timestampMs = timestampMs > 0 ? timestampMs : System.currentTimeMillis();
        this.dateString = (dateString != null && !dateString.trim().isEmpty()) ? dateString : formatDateString(this.timestampMs);
        this.mealType = mealType != null ? mealType : MealType.OTHER;
        this.name = this.mealType.getDisplayName();
        this.estimationNote = "AIによる推定値です。";
        this.sourceType = "AI_ESTIMATE";
        this.isUserModified = false;
    }

    public MealRecord(String id, String dateString, long timestampMs, MealType mealType,
                      String name, String note, Double calories, Double protein, Double fat,
                      Double carbohydrates, Double fiber, Double sugar, Double salt,
                      String estimationNote, boolean isUserModified) {
        this(id, dateString, timestampMs, mealType, name, note, calories, protein, fat,
                carbohydrates, fiber, sugar, salt, estimationNote, "AI_ESTIMATE", isUserModified);
    }

    public MealRecord(String id, String dateString, long timestampMs, MealType mealType,
                      String name, String note, Double calories, Double protein, Double fat,
                      Double carbohydrates, Double fiber, Double sugar, Double salt,
                      String estimationNote, String sourceType, boolean isUserModified) {
        this.id = (id != null && !id.trim().isEmpty()) ? id : UUID.randomUUID().toString();
        this.timestampMs = timestampMs > 0 ? timestampMs : System.currentTimeMillis();
        this.dateString = (dateString != null && !dateString.trim().isEmpty()) ? dateString : formatDateString(this.timestampMs);
        this.mealType = mealType != null ? mealType : MealType.OTHER;
        this.name = (name != null && !name.trim().isEmpty()) ? name.trim() : "食事";
        this.note = note != null ? note.trim() : "";
        this.calories = calories;
        this.protein = protein;
        this.fat = fat;
        this.carbohydrates = carbohydrates;
        this.fiber = fiber;
        this.sugar = sugar;
        this.salt = salt;
        this.estimationNote = estimationNote != null ? estimationNote : "AIによる推定値です。";
        this.sourceType = sourceType != null ? sourceType : "AI_ESTIMATE";
        this.isUserModified = isUserModified;
    }

    public static String formatDateString(long timeMillis) {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault());
        return sdf.format(new Date(timeMillis));
    }

    public static String formatTimeString(long timeMillis) {
        SimpleDateFormat sdf = new SimpleDateFormat("HH:mm", Locale.getDefault());
        return sdf.format(new Date(timeMillis));
    }

    public String getId() {
        return id;
    }

    public String getDateString() {
        return dateString;
    }

    public void setDateString(String dateString) {
        this.dateString = dateString;
    }

    public long getTimestampMs() {
        return timestampMs;
    }

    public void setTimestampMs(long timestampMs) {
        this.timestampMs = timestampMs;
        this.dateString = formatDateString(timestampMs);
    }

    public MealType getMealType() {
        return mealType;
    }

    public void setMealType(MealType mealType) {
        this.mealType = mealType;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = (name != null && !name.trim().isEmpty()) ? name.trim() : "食事";
    }

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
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

    public Double getCarbs() {
        return carbohydrates;
    }

    public void setCarbs(Double carbs) {
        this.carbohydrates = carbs;
    }

    public Double getFiber() {
        return fiber;
    }

    public void setFiber(Double fiber) {
        this.fiber = fiber;
    }

    public Double getSugar() {
        return sugar;
    }

    public void setSugar(Double sugar) {
        this.sugar = sugar;
    }

    public Double getSalt() {
        return salt;
    }

    public void setSalt(Double salt) {
        this.salt = salt;
    }

    public String getEstimationNote() {
        return estimationNote;
    }

    public void setEstimationNote(String estimationNote) {
        this.estimationNote = estimationNote;
    }

    public String getSourceType() {
        return sourceType;
    }

    public void setSourceType(String sourceType) {
        this.sourceType = sourceType;
    }

    public boolean isUserModified() {
        return isUserModified;
    }

    public void setUserModified(boolean userModified) {
        isUserModified = userModified;
    }

    public List<FoodItem> getFoodItems() {
        return foodItems;
    }

    public void setFoodItems(List<FoodItem> items) {
        this.foodItems.clear();
        if (items != null) {
            for (FoodItem item : items) {
                if (item != null) {
                    item.setMealId(this.id);
                    this.foodItems.add(item);
                }
            }
        }
    }

    public void addFoodItem(FoodItem item) {
        if (item != null) {
            item.setMealId(this.id);
            this.foodItems.add(item);
        }
    }

    /**
     * Formats food items as a concise readable summary string (e.g. "ご飯, 鶏胸肉, サラダ").
     */
    public String getFoodItemsSummary() {
        if (foodItems.isEmpty()) {
            return note != null && !note.isEmpty() ? note : "食品明細なし";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < foodItems.size(); i++) {
            FoodItem item = foodItems.get(i);
            sb.append(item.getName());
            if (item.getPortion() != null && !item.getPortion().isEmpty()) {
                sb.append(" (").append(item.getPortion()).append(")");
            }
            if (i < foodItems.size() - 1) {
                sb.append("、");
            }
        }
        return sb.toString();
    }

    /**
     * Creates an independent deep copy (including FoodItem entries) so edits never mutate the original.
     */
    public MealRecord createCopy() {
        MealRecord copy = new MealRecord(id, dateString, timestampMs, mealType, name, note,
                calories, protein, fat, carbohydrates, fiber, sugar, salt,
                estimationNote, sourceType, isUserModified);
        for (FoodItem item : foodItems) {
            copy.foodItems.add(new FoodItem(item.getId(), this.id, item.getName(), item.getPortion(),
                    item.getCalories(), item.getProtein(), item.getFat(), item.getCarbohydrates()));
        }
        return copy;
    }

    public JSONObject toJsonObject() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("id", id);
        obj.put("dateString", dateString);
        obj.put("timestampMs", timestampMs);
        obj.put("mealType", mealType != null ? mealType.name() : MealType.OTHER.name());
        obj.put("name", name);
        obj.put("note", note);

        if (calories != null) obj.put("calories", calories);
        if (protein != null) obj.put("protein", protein);
        if (fat != null) obj.put("fat", fat);
        if (carbohydrates != null) obj.put("carbohydrates", carbohydrates);
        if (fiber != null) obj.put("fiber", fiber);
        if (sugar != null) obj.put("sugar", sugar);
        if (salt != null) obj.put("salt", salt);

        obj.put("estimationNote", estimationNote);
        obj.put("sourceType", sourceType != null ? sourceType : "AI_ESTIMATE");
        obj.put("isUserModified", isUserModified);

        JSONArray itemArr = new JSONArray();
        for (FoodItem item : foodItems) {
            itemArr.put(item.toJsonObject());
        }
        obj.put("foodItems", itemArr);
        return obj;
    }

    public static MealRecord fromJsonObject(JSONObject obj) {
        if (obj == null) return null;
        String id = obj.optString("id", UUID.randomUUID().toString());
        long timestampMs = obj.optLong("timestampMs", System.currentTimeMillis());
        String dateStr = obj.optString("dateString", formatDateString(timestampMs));
        MealType mealType = MealType.fromString(obj.optString("mealType", "OTHER"));
        String name = obj.optString("name", "食事");
        String note = obj.optString("note", "");

        Double calories = obj.has("calories") && !obj.isNull("calories") ? obj.optDouble("calories") : null;
        Double protein = obj.has("protein") && !obj.isNull("protein") ? obj.optDouble("protein") : null;
        Double fat = obj.has("fat") && !obj.isNull("fat") ? obj.optDouble("fat") : null;
        Double carbs = obj.has("carbohydrates") && !obj.isNull("carbohydrates") ? obj.optDouble("carbohydrates") : null;
        Double fiber = obj.has("fiber") && !obj.isNull("fiber") ? obj.optDouble("fiber") : null;
        Double sugar = obj.has("sugar") && !obj.isNull("sugar") ? obj.optDouble("sugar") : null;
        Double salt = obj.has("salt") && !obj.isNull("salt") ? obj.optDouble("salt") : null;

        String estNote = obj.optString("estimationNote", "AIによる推定値です。");
        String srcType = obj.optString("sourceType", "AI_ESTIMATE");
        boolean isModified = obj.optBoolean("isUserModified", false);

        MealRecord record = new MealRecord(id, dateStr, timestampMs, mealType, name, note,
                calories, protein, fat, carbs, fiber, sugar, salt, estNote, srcType, isModified);

        if (obj.has("foodItems")) {
            JSONArray arr = obj.optJSONArray("foodItems");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject itemObj = arr.optJSONObject(i);
                    FoodItem item = FoodItem.fromJsonObject(itemObj);
                    if (item != null) {
                        record.addFoodItem(item);
                    }
                }
            }
        }
        return record;
    }

    public void recalculateTotals() {
        double totalCal = 0;
        double totalP = 0;
        double totalF = 0;
        double totalC = 0;
        boolean hasCal = false;
        boolean hasP = false;
        boolean hasF = false;
        boolean hasC = false;

        for (FoodItem item : foodItems) {
            if (item.getCalories() != null) {
                totalCal += item.getCalories();
                hasCal = true;
            }
            if (item.getProtein() != null) {
                totalP += item.getProtein();
                hasP = true;
            }
            if (item.getFat() != null) {
                totalF += item.getFat();
                hasF = true;
            }
            if (item.getCarbohydrates() != null) {
                totalC += item.getCarbohydrates();
                hasC = true;
            }
        }

        if (hasCal) this.calories = totalCal;
        if (hasP) this.protein = totalP;
        if (hasF) this.fat = totalF;
        if (hasC) this.carbohydrates = totalC;
    }

    public JSONObject toJson() throws JSONException {
        return toJsonObject();
    }

    public static MealRecord fromJson(JSONObject obj) {
        return fromJsonObject(obj);
    }
}
