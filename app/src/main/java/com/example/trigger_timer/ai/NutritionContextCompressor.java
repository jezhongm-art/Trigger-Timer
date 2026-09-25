package com.example.trigger_timer.ai;

import android.content.Context;
import android.util.Log;

import com.example.trigger_timer.manager.MealRepository;
import com.example.trigger_timer.model.DailyNutritionSummary;
import com.example.trigger_timer.model.FoodItem;
import com.example.trigger_timer.model.MealRecord;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Builds and caches a compact, token-budgeted representation of a single date's
 * meal records for injection into the Gemini system prompt.
 *
 * Guarantees:
 * - NEVER sends all dates: Only queries and serializes the single target date.
 * - Strips all internal metadata (IDs, timestamps, file paths, modified flags).
 * - Distinguishes between zero and uncalculated/unknown values.
 * - Thread-safe in-memory caching invalidated automatically when meals change.
 */
public class NutritionContextCompressor {

    private static final String TAG = "NutritionCompressor";
    public static final int MAX_NUTRITION_TOKENS = 1200;

    private static NutritionContextCompressor instance;
    private final MealRepository repository;
    private final Map<String, String> summaryCache = new ConcurrentHashMap<>();

    public NutritionContextCompressor(MealRepository repository) {
        this.repository = repository;
        if (this.repository != null) {
            this.repository.addListener(this::invalidateCacheForDate);
        }
    }

    public static synchronized NutritionContextCompressor getInstance(Context context) {
        if (instance == null) {
            instance = new NutritionContextCompressor(context != null ? MealRepository.getInstance(context.getApplicationContext()) : null);
        }
        return instance;
    }

    public void invalidateCacheForDate(String dateString) {
        if (dateString != null) {
            summaryCache.remove(dateString);
            Log.d(TAG, "Invalidated nutrition context cache for: " + dateString);
        } else {
            summaryCache.clear();
        }
    }

    public void clearCache() {
        summaryCache.clear();
    }

    /**
     * Builds the compact nutrition context string for a single date.
     * Uses cache if available; otherwise queries repository synchronously.
     */
    public String buildCompactNutritionContext(String targetDate) {
        if (targetDate == null || targetDate.trim().isEmpty()) {
            return "";
        }

        String cached = summaryCache.get(targetDate);
        if (cached != null) {
            return cached;
        }

        if (repository == null) {
            return "";
        }

        List<MealRecord> records = repository.getMealRecordsForDateSync(targetDate);
        String compressed = formatMealRecordsCompact(targetDate, records);
        summaryCache.put(targetDate, compressed);
        return compressed;
    }

    /**
     * Formats meal records into a clean, token-efficient text block.
     */
    public static String formatMealRecordsCompact(String targetDate, List<MealRecord> records) {
        if (records == null || records.isEmpty()) {
            return "【" + targetDate + " 食事記録】\nこの日の登録された食事記録はありません。\n";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("【").append(targetDate).append(" 食事記録 (アプリ登録・AI推定値)】\n");

        for (MealRecord r : records) {
            sb.append("・").append(r.getMealType().getDisplayName()).append("「").append(r.getName()).append("」");

            if (r.getCalories() != null) {
                sb.append(" (約").append(Math.round(r.getCalories())).append("kcal");
                if (r.getProtein() != null || r.getFat() != null || r.getCarbohydrates() != null) {
                    sb.append(", P:").append(r.getProtein() != null ? String.format(Locale.getDefault(), "%.1fg", r.getProtein()) : "-");
                    sb.append(" F:").append(r.getFat() != null ? String.format(Locale.getDefault(), "%.1fg", r.getFat()) : "-");
                    sb.append(" C:").append(r.getCarbohydrates() != null ? String.format(Locale.getDefault(), "%.1fg", r.getCarbohydrates()) : "-");
                }
                sb.append(")");
            } else {
                sb.append(" (カロリー未計算)");
            }

            // Food items breakdown
            List<FoodItem> items = r.getFoodItems();
            if (!items.isEmpty()) {
                sb.append("\n  食品: ");
                for (int i = 0; i < items.size(); i++) {
                    FoodItem item = items.get(i);
                    sb.append(item.getName());
                    if (item.getPortion() != null && !item.getPortion().isEmpty()) {
                        sb.append(" (").append(item.getPortion()).append(")");
                    }
                    if (i < items.size() - 1) sb.append(", ");
                }
            } else if (r.getNote() != null && !r.getNote().isEmpty()) {
                sb.append("\n  内容: ").append(r.getNote());
            }
            sb.append("\n");
        }

        // Daily Totals
        DailyNutritionSummary summary = DailyNutritionSummary.fromMealRecords(targetDate, records);
        sb.append("【1日合計】");
        sb.append("カロリー: ").append(summary.getFormattedCalories());
        sb.append(" | タンパク質: ").append(summary.getFormattedProtein());
        sb.append(" | 脂質: ").append(summary.getFormattedFat());
        sb.append(" | 炭水化物: ").append(summary.getFormattedCarbohydrates());

        if (summary.getTotalFiber() != null || summary.getTotalSugar() != null || summary.getTotalSalt() != null) {
            sb.append("\n  (食物繊維: ").append(summary.getFormattedFiber())
              .append(", 糖質: ").append(summary.getFormattedSugar())
              .append(", 塩分: ").append(summary.getFormattedSalt()).append(")");
        }

        if (summary.hasIncompleteData()) {
            sb.append("\n※一部の食事に栄養素未計算または推定不可の項目が含まれています。\n");
        } else {
            sb.append("\n");
        }

        return sb.toString();
    }
}
