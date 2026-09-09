package com.example.trigger_timer.ui.dialog;

import android.app.Dialog;
import android.content.Context;
import android.os.Bundle;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.example.trigger_timer.R;
import com.example.trigger_timer.manager.MealRepository;
import com.example.trigger_timer.model.FoodItem;
import com.example.trigger_timer.model.MealRecord;
import com.example.trigger_timer.model.MealType;
import com.google.android.material.button.MaterialButton;

import java.util.Locale;

/**
 * Dialog for adding or editing a MealRecord manually.
 */
public class MealEditDialog extends Dialog {

    public interface OnMealSavedListener {
        void onMealSaved(MealRecord record);
    }

    private final String targetDateString;
    private final MealRecord existingRecord;
    private final OnMealSavedListener listener;

    private TextView tvEditMealTitle;
    private RadioGroup rgMealType;
    private RadioButton rbBreakfast;
    private RadioButton rbLunch;
    private RadioButton rbDinner;
    private RadioButton rbSnack;
    private EditText etMealName;
    private EditText etFoodItemsNote;
    private EditText etCalories;
    private EditText etProtein;
    private EditText etFat;
    private EditText etCarbs;
    private MaterialButton btnCancelEditMeal;
    private MaterialButton btnSaveEditMeal;

    public MealEditDialog(@NonNull Context context, String targetDateString,
                          MealRecord existingRecord, OnMealSavedListener listener) {
        super(context);
        this.targetDateString = targetDateString;
        this.existingRecord = existingRecord;
        this.listener = listener;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setContentView(R.layout.dialog_edit_meal);

        if (getWindow() != null) {
            getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        }

        initViews();
        populateData();
        setupListeners();
    }

    private void initViews() {
        tvEditMealTitle = findViewById(R.id.tvEditMealTitle);
        rgMealType = findViewById(R.id.rgMealType);
        rbBreakfast = findViewById(R.id.rbBreakfast);
        rbLunch = findViewById(R.id.rbLunch);
        rbDinner = findViewById(R.id.rbDinner);
        rbSnack = findViewById(R.id.rbSnack);
        etMealName = findViewById(R.id.etMealName);
        etFoodItemsNote = findViewById(R.id.etFoodItemsNote);
        etCalories = findViewById(R.id.etCalories);
        etProtein = findViewById(R.id.etProtein);
        etFat = findViewById(R.id.etFat);
        etCarbs = findViewById(R.id.etCarbs);
        btnCancelEditMeal = findViewById(R.id.btnCancelEditMeal);
        btnSaveEditMeal = findViewById(R.id.btnSaveEditMeal);
    }

    private void populateData() {
        if (existingRecord != null) {
            tvEditMealTitle.setText("食事記録の編集");
            etMealName.setText(existingRecord.getName());
            etFoodItemsNote.setText(existingRecord.getFoodItemsSummary());

            if (existingRecord.getCalories() != null) {
                etCalories.setText(String.format(Locale.US, "%.0f", existingRecord.getCalories()));
            }
            if (existingRecord.getProtein() != null) {
                etProtein.setText(String.format(Locale.US, "%.1f", existingRecord.getProtein()));
            }
            if (existingRecord.getFat() != null) {
                etFat.setText(String.format(Locale.US, "%.1f", existingRecord.getFat()));
            }
            if (existingRecord.getCarbohydrates() != null) {
                etCarbs.setText(String.format(Locale.US, "%.1f", existingRecord.getCarbohydrates()));
            }

            switch (existingRecord.getMealType()) {
                case BREAKFAST: rbBreakfast.setChecked(true); break;
                case LUNCH: rbLunch.setChecked(true); break;
                case DINNER: rbDinner.setChecked(true); break;
                case SNACK: rbSnack.setChecked(true); break;
                default: rbLunch.setChecked(true); break;
            }
        } else {
            tvEditMealTitle.setText("食事記録の追加");
            rbLunch.setChecked(true);
        }
    }

    private void setupListeners() {
        btnCancelEditMeal.setOnClickListener(v -> dismiss());

        btnSaveEditMeal.setOnClickListener(v -> {
            String name = etMealName.getText().toString().trim();
            if (name.isEmpty()) {
                etMealName.setError("食事名を入力してください");
                return;
            }

            MealType type = MealType.OTHER;
            int checkedId = rgMealType.getCheckedRadioButtonId();
            if (checkedId == R.id.rbBreakfast) type = MealType.BREAKFAST;
            else if (checkedId == R.id.rbLunch) type = MealType.LUNCH;
            else if (checkedId == R.id.rbDinner) type = MealType.DINNER;
            else if (checkedId == R.id.rbSnack) type = MealType.SNACK;

            String foodNotes = etFoodItemsNote.getText().toString().trim();

            Double calories = parseDouble(etCalories.getText().toString().trim());
            Double protein = parseDouble(etProtein.getText().toString().trim());
            Double fat = parseDouble(etFat.getText().toString().trim());
            Double carbs = parseDouble(etCarbs.getText().toString().trim());

            MealRecord recordToSave = (existingRecord != null) ? existingRecord : new MealRecord();
            recordToSave.setDateString(targetDateString);
            recordToSave.setName(name);
            recordToSave.setMealType(type);
            recordToSave.setNote(foodNotes);
            recordToSave.setCalories(calories);
            recordToSave.setProtein(protein);
            recordToSave.setFat(fat);
            recordToSave.setCarbohydrates(carbs);
            recordToSave.setUserModified(true);

            // Update food items from foodNotes if entered
            if (!foodNotes.isEmpty()) {
                recordToSave.getFoodItems().clear();
                String[] items = foodNotes.split("[,、\n]");
                for (String itm : items) {
                    String clean = itm.trim();
                    if (!clean.isEmpty()) {
                        recordToSave.addFoodItem(new FoodItem(clean, "", null, null, null, null));
                    }
                }
            }

            MealRepository.getInstance(getContext()).saveMealRecord(recordToSave, new MealRepository.OperationCallback() {
                @Override
                public void onSuccess() {
                    Toast.makeText(getContext(), "食事記録を保存しました", Toast.LENGTH_SHORT).show();
                    if (listener != null) listener.onMealSaved(recordToSave);
                    dismiss();
                }

                @Override
                public void onError(Exception e) {
                    Toast.makeText(getContext(), "保存に失敗しました: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private Double parseDouble(String str) {
        if (str == null || str.trim().isEmpty()) return null;
        try {
            return Double.parseDouble(str.trim());
        } catch (Exception e) {
            return null;
        }
    }
}
