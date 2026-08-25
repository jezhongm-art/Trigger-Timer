package com.example.trigger_timer.ui;

import android.os.Bundle;
import android.widget.ImageView;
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
import com.example.trigger_timer.model.StepType;
import com.example.trigger_timer.model.TrainingRecipe;
import com.example.trigger_timer.model.TrainingStep;
import com.example.trigger_timer.ui.adapter.RecipeStepEditAdapter;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;

import java.util.ArrayList;
import java.util.List;

public class RecipeEditActivity extends AppCompatActivity {
    public static final String EXTRA_RECIPE_ID = "extra_recipe_id";

    private TextInputEditText etRecipeName;
    private TextInputEditText etRecipeDesc;
    private TextView tvEditTitle;
    private TextView tvSetCountBadge;
    private RecyclerView rvEditSteps;
    private MaterialButton btnAddStep;
    private MaterialButton btnSaveRecipe;
    private ImageView btnBackEdit;

    private RecipeManager recipeManager;
    private RecipeStepEditAdapter adapter;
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
        rvEditSteps = findViewById(R.id.rvEditSteps);
        btnAddStep = findViewById(R.id.btnAddStep);
        btnSaveRecipe = findViewById(R.id.btnSaveRecipe);
        btnBackEdit = findViewById(R.id.btnBackEdit);
    }

    private void setupAdapter() {
        adapter = new RecipeStepEditAdapter(this, this::updateSetCountBadge);
        rvEditSteps.setLayoutManager(new LinearLayoutManager(this));
        rvEditSteps.setAdapter(adapter);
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
            adapter.setSteps(targetRecipe.getSteps());
        } else {
            isEditMode = false;
            tvEditTitle.setText("レシピの作成");
            targetRecipe = new TrainingRecipe();

            // Default 3 sets (each 2:00 rest)
            List<TrainingStep> defaultSteps = new ArrayList<>();
            for (int i = 1; i <= 3; i++) {
                defaultSteps.add(new TrainingStep(StepType.SET, i, 0, "セット " + i));
                defaultSteps.add(new TrainingStep(StepType.REST, i, 120, "インターバル 02:00"));
            }
            adapter.setSteps(defaultSteps);
        }
        updateSetCountBadge();
    }

    private void setupListeners() {
        btnBackEdit.setOnClickListener(v -> finish());

        btnAddStep.setOnClickListener(v -> {
            adapter.addSet(120); // Default 2:00 interval
            rvEditSteps.smoothScrollToPosition(adapter.getItemCount() - 1);
        });

        btnSaveRecipe.setOnClickListener(v -> saveRecipeAndFinish());
    }

    private void updateSetCountBadge() {
        int setCount = adapter.getSetCount();
        tvSetCountBadge.setText("合計 " + setCount + "セット");
    }

    private void saveRecipeAndFinish() {
        String name = etRecipeName.getText() != null ? etRecipeName.getText().toString().trim() : "";
        String desc = etRecipeDesc.getText() != null ? etRecipeDesc.getText().toString().trim() : "";

        if (name.isEmpty()) {
            etRecipeName.setError("レシピ名を入力してください");
            etRecipeName.requestFocus();
            return;
        }

        List<TrainingStep> steps = adapter.getSteps();
        if (steps.isEmpty()) {
            Toast.makeText(this, "最低1セットは必要です", Toast.LENGTH_SHORT).show();
            return;
        }

        targetRecipe.setName(name);
        targetRecipe.setDescription(desc);
        targetRecipe.setSteps(steps);

        recipeManager.saveRecipe(targetRecipe);
        Toast.makeText(this, "レシピ「" + name + "」を保存しました", Toast.LENGTH_SHORT).show();
        finish();
    }
}
