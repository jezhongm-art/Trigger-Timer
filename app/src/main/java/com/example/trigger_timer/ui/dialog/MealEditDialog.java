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

import java.util.ArrayList;
import java.util.List;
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
    private final boolean persistOnSave;
    private String initialFoodNotesText = "";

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
        this(context, targetDateString, existingRecord, true, listener);
    }

    /**
     * @param persistOnSave false when the caller persists the edited copy itself (avoids double DB save)
     */
    public MealEditDialog(@NonNull Context context, String targetDateString,
                          MealRecord existingRecord, boolean persistOnSave,
                          OnMealSavedListener listener) {
        super(context);
        this.targetDateString = targetDateString;
        this.existingRecord = existingRecord;
        this.persistOnSave = persistOnSave;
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
            initialFoodNotesText = formatInitialFoodNotes(existingRecord);
            etFoodItemsNote.setText(initialFoodNotesText);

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

            MealRecord recordToSave = (existingRecord != null) ? existingRecord.createCopy() : new MealRecord();
            recordToSave.setDateString(targetDateString);
            recordToSave.setName(name);
            recordToSave.setMealType(type);
            recordToSave.setCalories(calories);
            recordToSave.setProtein(protein);
            recordToSave.setFat(fat);
            recordToSave.setCarbohydrates(carbs);
            recordToSave.setUserModified(true);
            applyFoodNotesUpdate(recordToSave, initialFoodNotesText, foodNotes);

            if (!persistOnSave) {
                if (listener != null) listener.onMealSaved(recordToSave);
                dismiss();
                return;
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

    private static final String NO_FOOD_ITEMS_LABEL = "食品明細なし";

    /**
     * Text shown initially in the food notes field. Never returns the display-only "食品明細なし" label.
     */
    public static String formatInitialFoodNotes(MealRecord record) {
        if (record == null) return "";
        if (!record.getFoodItems().isEmpty()) return record.getFoodItemsSummary();
        return record.getNote() != null ? record.getNote().trim() : "";
    }

    /**
     * Applies edited food notes while preserving portion and nutrients of existing FoodItems.
     */
    public static void applyFoodNotesUpdate(MealRecord recordToSave, String initialNotes, String editedNotes) {
        String cleanInitial = initialNotes != null ? initialNotes.trim() : "";
        String cleanEdited = editedNotes != null ? editedNotes.trim() : "";
        recordToSave.setNote(cleanEdited);

        if (cleanEdited.equals(cleanInitial)) return;
        if (cleanEdited.isEmpty()) {
            recordToSave.getFoodItems().clear();
            return;
        }

        List<FoodItem> remaining = new ArrayList<>(recordToSave.getFoodItems());
        recordToSave.getFoodItems().clear();
        for (String token : cleanEdited.split("[,、\n]")) {
            String clean = token.trim();
            if (clean.isEmpty() || NO_FOOD_ITEMS_LABEL.equals(clean)) continue;
            String baseName = clean.replaceFirst("\\s*[(（][^()（）]*[)）]\\s*$", "").trim();

            FoodItem match = null;
            for (FoodItem item : remaining) {
                String label = item.getName();
                if (item.getPortion() != null && !item.getPortion().isEmpty()) {
                    label = label + " (" + item.getPortion() + ")";
                }
                if (clean.equals(label) || clean.equals(item.getName()) || baseName.equals(item.getName())) {
                    match = item;
                    break;
                }
            }
            if (match != null) {
                remaining.remove(match);
                recordToSave.addFoodItem(match);
            } else {
                recordToSave.addFoodItem(new FoodItem(clean, "", null, null, null, null));
            }
        }
    }
}
