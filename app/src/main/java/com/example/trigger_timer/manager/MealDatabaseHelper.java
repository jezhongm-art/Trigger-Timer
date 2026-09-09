package com.example.trigger_timer.manager;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

/**
 * SQLite database helper for persistent storage of MealRecords and FoodItems.
 * Uses indexed date queries to ensure lightning-fast performance across thousands of records.
 */
public class MealDatabaseHelper extends SQLiteOpenHelper {

    private static final String DATABASE_NAME = "trigger_timer_nutrition.db";
    private static final int DATABASE_VERSION = 2;

    // Table names
    public static final String TABLE_MEALS = "meal_records";
    public static final String TABLE_FOOD_ITEMS = "food_items";

    // meal_records columns
    public static final String COL_MEAL_ID = "id";
    public static final String COL_MEAL_DATE = "date_string";
    public static final String COL_MEAL_TIMESTAMP = "timestamp_ms";
    public static final String COL_MEAL_TYPE = "meal_type";
    public static final String COL_MEAL_NAME = "name";
    public static final String COL_MEAL_NOTE = "note";
    public static final String COL_MEAL_CALORIES = "calories";
    public static final String COL_MEAL_PROTEIN = "protein";
    public static final String COL_MEAL_FAT = "fat";
    public static final String COL_MEAL_CARBS = "carbohydrates";
    public static final String COL_MEAL_FIBER = "fiber";
    public static final String COL_MEAL_SUGAR = "sugar";
    public static final String COL_MEAL_SALT = "salt";
    public static final String COL_MEAL_EST_NOTE = "estimation_note";
    public static final String COL_MEAL_SOURCE_TYPE = "source_type";
    public static final String COL_MEAL_MODIFIED = "is_user_modified";

    // food_items columns
    public static final String COL_ITEM_ID = "id";
    public static final String COL_ITEM_MEAL_ID = "meal_id";
    public static final String COL_ITEM_NAME = "name";
    public static final String COL_ITEM_PORTION = "portion";
    public static final String COL_ITEM_CALORIES = "calories";
    public static final String COL_ITEM_PROTEIN = "protein";
    public static final String COL_ITEM_FAT = "fat";
    public static final String COL_ITEM_CARBS = "carbohydrates";

    public MealDatabaseHelper(Context context) {
        super(context, DATABASE_NAME, null, DATABASE_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        // Create meal_records table
        String createMealsTable = "CREATE TABLE " + TABLE_MEALS + " (" +
                COL_MEAL_ID + " TEXT PRIMARY KEY, " +
                COL_MEAL_DATE + " TEXT NOT NULL, " +
                COL_MEAL_TIMESTAMP + " INTEGER NOT NULL, " +
                COL_MEAL_TYPE + " TEXT NOT NULL, " +
                COL_MEAL_NAME + " TEXT NOT NULL, " +
                COL_MEAL_NOTE + " TEXT, " +
                COL_MEAL_CALORIES + " REAL, " +
                COL_MEAL_PROTEIN + " REAL, " +
                COL_MEAL_FAT + " REAL, " +
                COL_MEAL_CARBS + " REAL, " +
                COL_MEAL_FIBER + " REAL, " +
                COL_MEAL_SUGAR + " REAL, " +
                COL_MEAL_SALT + " REAL, " +
                COL_MEAL_EST_NOTE + " TEXT, " +
                COL_MEAL_SOURCE_TYPE + " TEXT, " +
                COL_MEAL_MODIFIED + " INTEGER DEFAULT 0" +
                ");";
        db.execSQL(createMealsTable);

        // Index on date_string for instant queries by single date or range
        db.execSQL("CREATE INDEX idx_meal_date ON " + TABLE_MEALS + " (" + COL_MEAL_DATE + ");");

        // Create food_items table
        String createFoodTable = "CREATE TABLE " + TABLE_FOOD_ITEMS + " (" +
                COL_ITEM_ID + " TEXT PRIMARY KEY, " +
                COL_ITEM_MEAL_ID + " TEXT NOT NULL, " +
                COL_ITEM_NAME + " TEXT NOT NULL, " +
                COL_ITEM_PORTION + " TEXT, " +
                COL_ITEM_CALORIES + " REAL, " +
                COL_ITEM_PROTEIN + " REAL, " +
                COL_ITEM_FAT + " REAL, " +
                COL_ITEM_CARBS + " REAL, " +
                "FOREIGN KEY (" + COL_ITEM_MEAL_ID + ") REFERENCES " + TABLE_MEALS + "(" + COL_MEAL_ID + ") ON DELETE CASCADE" +
                ");";
        db.execSQL(createFoodTable);

        // Index on food_items meal_id
        db.execSQL("CREATE INDEX idx_food_meal_id ON " + TABLE_FOOD_ITEMS + " (" + COL_ITEM_MEAL_ID + ");");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            try {
                db.execSQL("ALTER TABLE " + TABLE_MEALS + " ADD COLUMN " + COL_MEAL_SOURCE_TYPE + " TEXT;");
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        db.setForeignKeyConstraintsEnabled(true);
    }
}
