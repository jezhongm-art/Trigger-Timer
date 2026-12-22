package com.example.trigger_timer.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.trigger_timer.R;
import com.example.trigger_timer.manager.RecipeManager;
import com.example.trigger_timer.model.Exercise;
import com.example.trigger_timer.model.ExerciseSetConfig;
import com.example.trigger_timer.model.TrainingRecipe;
import com.example.trigger_timer.ui.adapter.ExerciseEditAdapter;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class RecipeEditActivity extends BaseTriggerActivity implements ExerciseEditAdapter.OnExerciseActionListener {
    public static final String EXTRA_RECIPE_ID = "extra_recipe_id";

    private TextInputEditText etRecipeName;
    private TextInputEditText etRecipeDesc;
    private TextView tvEditTitle;
    private TextView tvSetCountBadge;
    private RecyclerView rvEditExercises;
    private MaterialButton btnAddExercise;
    private MaterialButton btnSaveRecipe;
    private ImageView btnBackEdit;

    private RecipeManager recipeManager;
    private ExerciseEditAdapter adapter;
    private TrainingRecipe targetRecipe;
    private boolean isEditMode = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_recipe_edit);

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.layoutRecipeEdit), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });

        recipeManager = RecipeManager.getInstance(this);

        initViews();
        setupAdapter();
        loadRecipeData();
        setupListeners();
    }

    private void initViews() {
        etRecipeName = findViewById(R.id.etRecipeName);
        etRecipeDesc = findViewById(R.id.etRecipeDesc);
        tvEditTitle = findViewById(R.id.tvEditTitle);
        tvSetCountBadge = findViewById(R.id.tvSetCountBadge);
        rvEditExercises = findViewById(R.id.rvEditExercises);
        btnAddExercise = findViewById(R.id.btnAddExercise);
        btnSaveRecipe = findViewById(R.id.btnSaveRecipe);
        btnBackEdit = findViewById(R.id.btnBackEdit);
    }

    private void setupAdapter() {
        adapter = new ExerciseEditAdapter(this, this);
        rvEditExercises.setLayoutManager(new LinearLayoutManager(this));
        rvEditExercises.setAdapter(adapter);
    }

    private void loadRecipeData() {
        String recipeId = getIntent().getStringExtra(EXTRA_RECIPE_ID);
        if (recipeId != null) {
            targetRecipe = recipeManager.getRecipeById(recipeId);
        }

        if (targetRecipe != null) {
            isEditMode = true;
            tvEditTitle.setText("レシピの編集");
            etRecipeName.setText(targetRecipe.getName());
            etRecipeDesc.setText(targetRecipe.getDescription());
            adapter.setExercises(targetRecipe.getExercises());
        } else {
            isEditMode = false;
            tvEditTitle.setText("レシピの作成");
            targetRecipe = new TrainingRecipe();

            // Default initial exercise
            List<Exercise> defaultExercises = new ArrayList<>();
            defaultExercises.add(new Exercise("懸垂", 3, 120));
            adapter.setExercises(defaultExercises);
        }
        updateBadge();
    }

    private void setupListeners() {
        btnBackEdit.setOnClickListener(v -> finish());
        btnAddExercise.setOnClickListener(v -> showExerciseDialog(null, -1));
        btnSaveRecipe.setOnClickListener(v -> saveRecipeAndFinish());
    }

    private void updateBadge() {
        int exCount = adapter.getItemCount();
        int totalSets = 0;
        for (Exercise ex : adapter.getExercises()) {
            totalSets += ex.getSetCount();
        }
        tvSetCountBadge.setText("合計 " + exCount + "種目 / " + totalSets + "セット");
    }

    @Override
    public void onEdit(Exercise exercise, int position) {
        showExerciseDialog(exercise, position);
    }

    @Override
    public void onDelete(Exercise exercise, int position) {
        if (adapter.getItemCount() <= 1) {
            Toast.makeText(this, "最低1種目は必要です", Toast.LENGTH_SHORT).show();
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle("種目の削除")
                .setMessage("「" + exercise.getName() + "」を削除しますか？")
                .setPositiveButton("削除", (dialog, which) -> {
                    adapter.removeExerciseAt(position);
                    updateBadge();
                })
                .setNegativeButton("キャンセル", null)
                .show();
    }

    @Override
    public void onChanged() {
        updateBadge();
    }

    private void showExerciseDialog(Exercise existing, int position) {
        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_edit_exercise, null);
        TextInputEditText etDialogExerciseName = dialogView.findViewById(R.id.etDialogExerciseName);
        ImageView btnSetMinus = dialogView.findViewById(R.id.btnSetMinus);
        ImageView btnSetPlus = dialogView.findViewById(R.id.btnSetPlus);
        TextView tvDialogSetCount = dialogView.findViewById(R.id.tvDialogSetCount);
        LinearLayout containerSetConfigs = dialogView.findViewById(R.id.containerSetConfigs);

        // Copy existing set configs or create default
        final List<ExerciseSetConfig> workingSets = new ArrayList<>();
        if (existing != null && existing.getSets() != null && !existing.getSets().isEmpty()) {
            for (ExerciseSetConfig sc : existing.getSets()) {
                workingSets.add(sc.createCopy());
            }
            etDialogExerciseName.setText(existing.getName());
        } else {
            // Default 3 sets
            workingSets.add(new ExerciseSetConfig(1, 120));
            workingSets.add(new ExerciseSetConfig(2, 120));
            workingSets.add(new ExerciseSetConfig(3, 150));
        }

        // Method to render dynamic per-set interval rows
        Runnable renderSetRows = () -> {
            tvDialogSetCount.setText(String.valueOf(workingSets.size()));
            containerSetConfigs.removeAllViews();
            LayoutInflater inflater = LayoutInflater.from(RecipeEditActivity.this);

            for (int i = 0; i < workingSets.size(); i++) {
                final int setIndex = i;
                final ExerciseSetConfig config = workingSets.get(i);
                View row = inflater.inflate(R.layout.item_dialog_set_config, containerSetConfigs, false);

                TextView tvSetLabel = row.findViewById(R.id.tvDialogItemSetLabel);
                TextView tvSetDesc = row.findViewById(R.id.tvDialogItemSetDesc);
                LinearLayout btnSelect = row.findViewById(R.id.btnDialogItemIntervalSelect);
                TextView tvInterval = row.findViewById(R.id.tvDialogItemInterval);

                int setNum = i + 1;
                tvSetLabel.setText("セット " + setNum);
                if (setNum == workingSets.size()) {
                    tvSetDesc.setText("休憩 (最終):");
                } else {
                    tvSetDesc.setText("休憩時間:");
                }

                tvInterval.setText(config.getFormattedInterval());

                btnSelect.setOnClickListener(v -> {
                    String[] options = {"30秒", "45秒", "1分00秒", "1分30秒", "2分00秒", "2分30秒", "3分00秒", "4分00秒", "5分00秒"};
                    int[] values = {30, 45, 60, 90, 120, 150, 180, 240, 300};

                    new MaterialAlertDialogBuilder(RecipeEditActivity.this)
                            .setTitle("セット " + setNum + " のインターバル")
                            .setItems(options, (d, which) -> {
                                config.setIntervalAfterSeconds(values[which]);
                                tvInterval.setText(config.getFormattedInterval());
                            })
                            .show();
                });

                containerSetConfigs.addView(row);
            }
        };

        renderSetRows.run();

        btnSetMinus.setOnClickListener(v -> {
            if (workingSets.size() > 1) {
                workingSets.remove(workingSets.size() - 1);
                renderSetRows.run();
            }
        });

        btnSetPlus.setOnClickListener(v -> {
            if (workingSets.size() < 30) {
                int nextNum = workingSets.size() + 1;
                int defaultInterval = workingSets.get(workingSets.size() - 1).getIntervalAfterSeconds();
                workingSets.add(new ExerciseSetConfig(nextNum, defaultInterval));
                renderSetRows.run();
            }
        });

        new MaterialAlertDialogBuilder(this)
                .setTitle(existing != null ? "種目の編集" : "種目の追加")
                .setView(dialogView)
                .setPositiveButton("保存", (dialog, which) -> {
                    String name = etDialogExerciseName.getText() != null ? etDialogExerciseName.getText().toString().trim() : "";
                    if (name.isEmpty()) {
                        name = "種目 " + (adapter.getItemCount() + 1);
                    }

                    // Re-index sets
                    for (int i = 0; i < workingSets.size(); i++) {
                        workingSets.get(i).setSetNumber(i + 1);
                    }

                    if (existing != null && position >= 0) {
                        existing.setName(name);
                        existing.setSets(workingSets);
                        adapter.updateExercise(position, existing);
                    } else {
                        Exercise newEx = new Exercise(name, workingSets);
                        adapter.addExercise(newEx);
                    }
                    updateBadge();
                })
                .setNegativeButton("キャンセル", null)
                .show();
    }

    private void saveRecipeAndFinish() {
        String name = etRecipeName.getText() != null ? etRecipeName.getText().toString().trim() : "";
        String desc = etRecipeDesc.getText() != null ? etRecipeDesc.getText().toString().trim() : "";

        if (name.isEmpty()) {
            etRecipeName.setError("レシピ名を入力してください");
            etRecipeName.requestFocus();
            return;
        }

        List<Exercise> exercises = adapter.getExercises();
        if (exercises.isEmpty()) {
            Toast.makeText(this, "最低1種目は必要です", Toast.LENGTH_SHORT).show();
            return;
        }

        targetRecipe.setName(name);
        targetRecipe.setDescription(desc);
        targetRecipe.setExercises(exercises);

        recipeManager.saveRecipe(targetRecipe);
        Toast.makeText(this, "レシピ「" + name + "」を保存しました", Toast.LENGTH_SHORT).show();
        finish();
    }
}
