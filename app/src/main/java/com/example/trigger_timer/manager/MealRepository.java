package com.example.trigger_timer.manager;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.example.trigger_timer.model.DailyNutritionSummary;
import com.example.trigger_timer.model.FoodItem;
import com.example.trigger_timer.model.MealRecord;
import com.example.trigger_timer.model.MealType;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Thread-safe singleton repository for persistent meal records.
 * Performs database I/O on a background thread and posts results to Main Thread.
 */
public class MealRepository {

    private static final String TAG = "MealRepository";

    public interface MealChangeListener {
        void onMealsChanged(String affectedDate);
    }

    public interface OperationCallback {
        void onSuccess();
        void onError(Exception e);
    }

    public interface DataCallback<T> {
        void onLoaded(T data);
    }

    private static MealRepository instance;
    private final MealDatabaseHelper dbHelper;
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<MealChangeListener> listeners = new CopyOnWriteArrayList<>();

    private MealRepository(Context context) {
        this.dbHelper = new MealDatabaseHelper(context.getApplicationContext());
    }

    public static synchronized MealRepository getInstance(Context context) {
        if (instance == null) {
            instance = new MealRepository(context);
        }
        return instance;
    }

    public void addListener(MealChangeListener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(MealChangeListener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    private void notifyMealsChanged(String dateString) {
        mainHandler.post(() -> {
            for (MealChangeListener listener : listeners) {
                listener.onMealsChanged(dateString);
            }
        });
    }

    // ─────────────────────────────────────────────────────────────
    // CRUD Operations (Background Thread)
    // ─────────────────────────────────────────────────────────────

    /**
     * Inserts or replaces a MealRecord and its FoodItems in a single SQLite transaction.
     */
    public void saveMealRecord(MealRecord record, OperationCallback callback) {
        if (record == null) return;
        ioExecutor.execute(() -> {
            SQLiteDatabase db = dbHelper.getWritableDatabase();
            db.beginTransaction();
            try {
                ContentValues cv = new ContentValues();
                cv.put(MealDatabaseHelper.COL_MEAL_ID, record.getId());
                cv.put(MealDatabaseHelper.COL_MEAL_DATE, record.getDateString());
                cv.put(MealDatabaseHelper.COL_MEAL_TIMESTAMP, record.getTimestampMs());
                cv.put(MealDatabaseHelper.COL_MEAL_TYPE, record.getMealType().name());
                cv.put(MealDatabaseHelper.COL_MEAL_NAME, record.getName());
                cv.put(MealDatabaseHelper.COL_MEAL_NOTE, record.getNote());

                if (record.getCalories() != null) cv.put(MealDatabaseHelper.COL_MEAL_CALORIES, record.getCalories());
                else cv.putNull(MealDatabaseHelper.COL_MEAL_CALORIES);

                if (record.getProtein() != null) cv.put(MealDatabaseHelper.COL_MEAL_PROTEIN, record.getProtein());
                else cv.putNull(MealDatabaseHelper.COL_MEAL_PROTEIN);

                if (record.getFat() != null) cv.put(MealDatabaseHelper.COL_MEAL_FAT, record.getFat());
                else cv.putNull(MealDatabaseHelper.COL_MEAL_FAT);

                if (record.getCarbohydrates() != null) cv.put(MealDatabaseHelper.COL_MEAL_CARBS, record.getCarbohydrates());
                else cv.putNull(MealDatabaseHelper.COL_MEAL_CARBS);

                if (record.getFiber() != null) cv.put(MealDatabaseHelper.COL_MEAL_FIBER, record.getFiber());
                else cv.putNull(MealDatabaseHelper.COL_MEAL_FIBER);

                if (record.getSugar() != null) cv.put(MealDatabaseHelper.COL_MEAL_SUGAR, record.getSugar());
                else cv.putNull(MealDatabaseHelper.COL_MEAL_SUGAR);

                if (record.getSalt() != null) cv.put(MealDatabaseHelper.COL_MEAL_SALT, record.getSalt());
                else cv.putNull(MealDatabaseHelper.COL_MEAL_SALT);

                cv.put(MealDatabaseHelper.COL_MEAL_EST_NOTE, record.getEstimationNote());
                if (record.getSourceType() != null) {
                    cv.put(MealDatabaseHelper.COL_MEAL_SOURCE_TYPE, record.getSourceType());
                } else {
                    cv.putNull(MealDatabaseHelper.COL_MEAL_SOURCE_TYPE);
                }
                cv.put(MealDatabaseHelper.COL_MEAL_MODIFIED, record.isUserModified() ? 1 : 0);

                db.insertWithOnConflict(MealDatabaseHelper.TABLE_MEALS, null, cv, SQLiteDatabase.CONFLICT_REPLACE);

                // Delete old items if any
                db.delete(MealDatabaseHelper.TABLE_FOOD_ITEMS,
                        MealDatabaseHelper.COL_ITEM_MEAL_ID + " = ?", new String[]{record.getId()});

                // Insert FoodItems
                for (FoodItem item : record.getFoodItems()) {
                    ContentValues icv = new ContentValues();
                    icv.put(MealDatabaseHelper.COL_ITEM_ID, item.getId());
                    icv.put(MealDatabaseHelper.COL_ITEM_MEAL_ID, record.getId());
                    icv.put(MealDatabaseHelper.COL_ITEM_NAME, item.getName());
                    icv.put(MealDatabaseHelper.COL_ITEM_PORTION, item.getPortion());
                    if (item.getCalories() != null) icv.put(MealDatabaseHelper.COL_ITEM_CALORIES, item.getCalories());
                    if (item.getProtein() != null) icv.put(MealDatabaseHelper.COL_ITEM_PROTEIN, item.getProtein());
                    if (item.getFat() != null) icv.put(MealDatabaseHelper.COL_ITEM_FAT, item.getFat());
                    if (item.getCarbohydrates() != null) icv.put(MealDatabaseHelper.COL_ITEM_CARBS, item.getCarbohydrates());
                    db.insert(MealDatabaseHelper.TABLE_FOOD_ITEMS, null, icv);
                }

                db.setTransactionSuccessful();
                Log.d(TAG, "Meal saved: " + record.getName() + " on " + record.getDateString());
                if (callback != null) mainHandler.post(callback::onSuccess);
                notifyMealsChanged(record.getDateString());
            } catch (Exception e) {
                Log.e(TAG, "Failed to save meal record", e);
                if (callback != null) mainHandler.post(() -> callback.onError(e));
            } finally {
                db.endTransaction();
            }
        });
    }

    /**
     * Deletes a MealRecord and associated FoodItems.
     */
    public void deleteMealRecord(String mealId, String dateString, OperationCallback callback) {
        if (mealId == null) return;
        ioExecutor.execute(() -> {
            SQLiteDatabase db = dbHelper.getWritableDatabase();
            db.beginTransaction();
            try {
                db.delete(MealDatabaseHelper.TABLE_FOOD_ITEMS,
                        MealDatabaseHelper.COL_ITEM_MEAL_ID + " = ?", new String[]{mealId});
                db.delete(MealDatabaseHelper.TABLE_MEALS,
                        MealDatabaseHelper.COL_MEAL_ID + " = ?", new String[]{mealId});
                db.setTransactionSuccessful();
                Log.d(TAG, "Meal deleted: " + mealId);
                if (callback != null) mainHandler.post(callback::onSuccess);
                notifyMealsChanged(dateString);
            } catch (Exception e) {
                Log.e(TAG, "Failed to delete meal record", e);
                if (callback != null) mainHandler.post(() -> callback.onError(e));
            } finally {
                db.endTransaction();
            }
        });
    }

    /**
     * Synchronously loads all meal records for a single date (for background builders like ContextCompressor).
     */
    public List<MealRecord> getMealRecordsForDateSync(String dateString) {
        List<MealRecord> list = new ArrayList<>();
        if (dateString == null) return list;

        SQLiteDatabase db = dbHelper.getReadableDatabase();
        Cursor cursor = db.query(MealDatabaseHelper.TABLE_MEALS,
                null,
                MealDatabaseHelper.COL_MEAL_DATE + " = ?",
                new String[]{dateString},
                null, null,
                MealDatabaseHelper.COL_MEAL_TIMESTAMP + " ASC");

        if (cursor != null) {
            while (cursor.moveToNext()) {
                MealRecord record = parseMealRecord(cursor);
                if (record != null) {
                    record.setFoodItems(getFoodItemsForMealSync(db, record.getId()));
                    list.add(record);
                }
            }
            cursor.close();
        }
        return list;
    }

    /**
     * Asynchronously loads all meal records for a single date (for UI).
     */
    public void getMealRecordsForDate(String dateString, DataCallback<List<MealRecord>> callback) {
        ioExecutor.execute(() -> {
            List<MealRecord> records = getMealRecordsForDateSync(dateString);
            if (callback != null) {
                mainHandler.post(() -> callback.onLoaded(records));
            }
        });
    }

    /**
     * Retrieves set of distinct date strings (YYYY-MM-DD) that have meal records within a month prefix (e.g. "2026-09").
     */
    public void getDatesWithMealsForMonth(String yearMonthPrefix, DataCallback<Set<String>> callback) {
        ioExecutor.execute(() -> {
            Set<String> dates = new HashSet<>();
            SQLiteDatabase db = dbHelper.getReadableDatabase();
            Cursor cursor = db.rawQuery(
                    "SELECT DISTINCT " + MealDatabaseHelper.COL_MEAL_DATE +
                            " FROM " + MealDatabaseHelper.TABLE_MEALS +
                            " WHERE " + MealDatabaseHelper.COL_MEAL_DATE + " LIKE ?",
                    new String[]{yearMonthPrefix + "%"});

            if (cursor != null) {
                while (cursor.moveToNext()) {
                    dates.add(cursor.getString(0));
                }
                cursor.close();
            }
            if (callback != null) {
                mainHandler.post(() -> callback.onLoaded(dates));
            }
        });
    }

    /**
     * Computes daily nutrition summary for a date asynchronously.
     */
    public void getDailySummary(String dateString, DataCallback<DailyNutritionSummary> callback) {
        ioExecutor.execute(() -> {
            List<MealRecord> records = getMealRecordsForDateSync(dateString);
            DailyNutritionSummary summary = DailyNutritionSummary.fromMealRecords(dateString, records);
            if (callback != null) {
                mainHandler.post(() -> callback.onLoaded(summary));
            }
        });
    }

    // ─────────────────────────────────────────────────────────────
    // Helper Row Parsers
    // ─────────────────────────────────────────────────────────────

    private List<FoodItem> getFoodItemsForMealSync(SQLiteDatabase db, String mealId) {
        List<FoodItem> items = new ArrayList<>();
        Cursor cursor = db.query(MealDatabaseHelper.TABLE_FOOD_ITEMS,
                null,
                MealDatabaseHelper.COL_ITEM_MEAL_ID + " = ?",
                new String[]{mealId},
                null, null, null);

        if (cursor != null) {
            while (cursor.moveToNext()) {
                String id = cursor.getString(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_ITEM_ID));
                String name = cursor.getString(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_ITEM_NAME));
                String portion = cursor.getString(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_ITEM_PORTION));

                Double cal = cursor.isNull(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_ITEM_CALORIES))
                        ? null : cursor.getDouble(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_ITEM_CALORIES));
                Double p = cursor.isNull(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_ITEM_PROTEIN))
                        ? null : cursor.getDouble(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_ITEM_PROTEIN));
                Double f = cursor.isNull(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_ITEM_FAT))
                        ? null : cursor.getDouble(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_ITEM_FAT));
                Double c = cursor.isNull(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_ITEM_CARBS))
                        ? null : cursor.getDouble(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_ITEM_CARBS));

                items.add(new FoodItem(id, mealId, name, portion, cal, p, f, c));
            }
            cursor.close();
        }
        return items;
    }

    private MealRecord parseMealRecord(Cursor cursor) {
        try {
            String id = cursor.getString(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_MEAL_ID));
            String date = cursor.getString(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_MEAL_DATE));
            long ts = cursor.getLong(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_MEAL_TIMESTAMP));
            String typeStr = cursor.getString(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_MEAL_TYPE));
            String name = cursor.getString(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_MEAL_NAME));
            String note = cursor.getString(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_MEAL_NOTE));

            Double cal = cursor.isNull(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_MEAL_CALORIES))
                    ? null : cursor.getDouble(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_MEAL_CALORIES));
            Double p = cursor.isNull(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_MEAL_PROTEIN))
                    ? null : cursor.getDouble(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_MEAL_PROTEIN));
            Double f = cursor.isNull(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_MEAL_FAT))
                    ? null : cursor.getDouble(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_MEAL_FAT));
            Double c = cursor.isNull(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_MEAL_CARBS))
                    ? null : cursor.getDouble(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_MEAL_CARBS));
            Double fiber = cursor.isNull(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_MEAL_FIBER))
                    ? null : cursor.getDouble(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_MEAL_FIBER));
            Double sugar = cursor.isNull(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_MEAL_SUGAR))
                    ? null : cursor.getDouble(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_MEAL_SUGAR));
            Double salt = cursor.isNull(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_MEAL_SALT))
                    ? null : cursor.getDouble(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_MEAL_SALT));

            String estNote = cursor.getString(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_MEAL_EST_NOTE));
            String sourceType = "AI_ESTIMATE";
            int srcIdx = cursor.getColumnIndex(MealDatabaseHelper.COL_MEAL_SOURCE_TYPE);
            if (srcIdx != -1 && !cursor.isNull(srcIdx)) {
                sourceType = cursor.getString(srcIdx);
            }
            boolean isModified = cursor.getInt(cursor.getColumnIndexOrThrow(MealDatabaseHelper.COL_MEAL_MODIFIED)) == 1;

            return new MealRecord(id, date, ts, MealType.fromString(typeStr), name, note,
                    cal, p, f, c, fiber, sugar, salt, estNote, sourceType, isModified);
        } catch (Exception e) {
            Log.e(TAG, "Error parsing meal record row", e);
            return null;
        }
    }
}
