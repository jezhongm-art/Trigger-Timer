package com.example.trigger_timer.model;

import java.util.List;
import java.util.Locale;

/**
 * Aggregated nutritional totals for a single calendar day.
 * Accurately tracks incomplete/uncalculated metrics without assuming zero.
 */
public class DailyNutritionSummary {

    private final String dateString;
    private final int mealCount;

    private final Double totalCalories;
    private final Double totalProtein;
    private final Double totalFat;
    private final Double totalCarbohydrates;
    private final Double totalFiber;
    private final Double totalSugar;
    private final Double totalSalt;

    private final boolean hasIncompleteData;

    public DailyNutritionSummary(String dateString, int mealCount,
                                 Double totalCalories, Double totalProtein, Double totalFat,
                                 Double totalCarbohydrates, Double totalFiber, Double totalSugar,
                                 Double totalSalt, boolean hasIncompleteData) {
        this.dateString = dateString;
        this.mealCount = mealCount;
        this.totalCalories = totalCalories;
        this.totalProtein = totalProtein;
        this.totalFat = totalFat;
        this.totalCarbohydrates = totalCarbohydrates;
        this.totalFiber = totalFiber;
        this.totalSugar = totalSugar;
        this.totalSalt = totalSalt;
        this.hasIncompleteData = hasIncompleteData;
    }

    /**
     * Computes daily totals from a list of meal records for that date.
     */
    public static DailyNutritionSummary calculate(String dateString, List<MealRecord> records) {
        return fromMealRecords(dateString, records);
    }

    public static DailyNutritionSummary fromMealRecords(String dateString, List<MealRecord> records) {
        if (records == null || records.isEmpty()) {
            return new DailyNutritionSummary(dateString, 0, null, null, null, null, null, null, null, false);
        }

        double calSum = 0;
        int calCount = 0;
        double pSum = 0;
        int pCount = 0;
        double fSum = 0;
        int fCount = 0;
        double cSum = 0;
        int cCount = 0;
        double fiberSum = 0;
        int fiberCount = 0;
        double sugarSum = 0;
        int sugarCount = 0;
        double saltSum = 0;
        int saltCount = 0;

        boolean incomplete = false;

        for (MealRecord r : records) {
            if (r.getCalories() != null) {
                calSum += r.getCalories();
                calCount++;
            } else {
                incomplete = true;
            }

            if (r.getProtein() != null) {
                pSum += r.getProtein();
                pCount++;
            } else {
                incomplete = true;
            }

            if (r.getFat() != null) {
                fSum += r.getFat();
                fCount++;
            } else {
                incomplete = true;
            }

            if (r.getCarbohydrates() != null) {
                cSum += r.getCarbohydrates();
                cCount++;
            } else {
                incomplete = true;
            }

            if (r.getFiber() != null) {
                fiberSum += r.getFiber();
                fiberCount++;
            }
            if (r.getSugar() != null) {
                sugarSum += r.getSugar();
                sugarCount++;
            }
            if (r.getSalt() != null) {
                saltSum += r.getSalt();
                saltCount++;
            }
        }

        Double cal = calCount > 0 ? calSum : null;
        Double p = pCount > 0 ? pSum : null;
        Double f = fCount > 0 ? fSum : null;
        Double c = cCount > 0 ? cSum : null;
        Double fiber = fiberCount > 0 ? fiberSum : null;
        Double sugar = sugarCount > 0 ? sugarSum : null;
        Double salt = saltCount > 0 ? saltSum : null;

        return new DailyNutritionSummary(dateString, records.size(), cal, p, f, c, fiber, sugar, salt, incomplete);
    }

    public String getDateString() {
        return dateString;
    }

    public int getMealCount() {
        return mealCount;
    }

    public Double getTotalCalories() {
        return totalCalories;
    }

    public Double getTotalProtein() {
        return totalProtein;
    }

    public Double getTotalFat() {
        return totalFat;
    }

    public Double getTotalCarbohydrates() {
        return totalCarbohydrates;
    }

    public Double getTotalCarbs() {
        return totalCarbohydrates;
    }

    public Double getTotalFiber() {
        return totalFiber;
    }

    public Double getTotalSugar() {
        return totalSugar;
    }

    public Double getTotalSalt() {
        return totalSalt;
    }

    public boolean hasIncompleteData() {
        return hasIncompleteData;
    }

    public String getFormattedCalories() {
        if (totalCalories == null) return "未計算";
        return String.format(Locale.getDefault(), "%,d kcal", Math.round(totalCalories));
    }

    public String getFormattedProtein() {
        if (totalProtein == null) return "-";
        return String.format(Locale.getDefault(), "%.1fg", totalProtein);
    }

    public String getFormattedFat() {
        if (totalFat == null) return "-";
        return String.format(Locale.getDefault(), "%.1fg", totalFat);
    }

    public String getFormattedCarbohydrates() {
        if (totalCarbohydrates == null) return "-";
        return String.format(Locale.getDefault(), "%.1fg", totalCarbohydrates);
    }

    public String getFormattedFiber() {
        if (totalFiber == null) return "-";
        return String.format(Locale.getDefault(), "%.1fg", totalFiber);
    }

    public String getFormattedSugar() {
        if (totalSugar == null) return "-";
        return String.format(Locale.getDefault(), "%.1fg", totalSugar);
    }

    public String getFormattedSalt() {
        if (totalSalt == null) return "-";
        return String.format(Locale.getDefault(), "%.1fg", totalSalt);
    }
}
