package com.example.trigger_timer.ui;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.trigger_timer.MainActivity;
import com.example.trigger_timer.R;
import com.example.trigger_timer.manager.RecipeExecutionManager;
import com.example.trigger_timer.manager.RecipeManager;
import com.example.trigger_timer.model.TrainingRecipe;
import com.example.trigger_timer.ui.adapter.RecipeListAdapter;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;

import java.util.List;

public class RecipeListActivity extends AppCompatActivity implements RecipeListAdapter.OnRecipeActionListener {

    private RecyclerView rvRecipes;
    private ExtendedFloatingActionButton fabCreateRecipe;
    private ImageView btnBack;
    private ImageView btnAddRecipeHeader;

    private RecipeManager recipeManager;
    private RecipeListAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_recipe_list);

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.layoutRecipeList), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });

        recipeManager = RecipeManager.getInstance(this);

        initViews();
        setupRecyclerView();
        setupListeners();
    }

    @Override
    protected void onResume() {
        super.onResume();
        loadRecipes();
    }

    private void initViews() {
        rvRecipes = findViewById(R.id.rvRecipes);
        fabCreateRecipe = findViewById(R.id.fabCreateRecipe);
        btnBack = findViewById(R.id.btnBack);
        btnAddRecipeHeader = findViewById(R.id.btnAddRecipeHeader);
    }

    private void setupRecyclerView() {
        adapter = new RecipeListAdapter(this, this);
        rvRecipes.setLayoutManager(new LinearLayoutManager(this));
        rvRecipes.setAdapter(adapter);
    }

    private void setupListeners() {
        btnBack.setOnClickListener(v -> finish());
        btnAddRecipeHeader.setOnClickListener(v -> openCreateRecipe());
        fabCreateRecipe.setOnClickListener(v -> openCreateRecipe());
    }

    private void loadRecipes() {
        List<TrainingRecipe> recipes = recipeManager.getAllRecipes();
        adapter.setRecipes(recipes);
    }

    private void openCreateRecipe() {
        Intent intent = new Intent(this, RecipeEditActivity.class);
        startActivity(intent);
    }

    private void openEditRecipe(String recipeId) {
        Intent intent = new Intent(this, RecipeEditActivity.class);
        intent.putExtra(RecipeEditActivity.EXTRA_RECIPE_ID, recipeId);
        startActivity(intent);
    }

    @Override
    public void onStartRecipe(TrainingRecipe recipe) {
        if (recipe == null) return;
        recipeManager.setSelectedRecipeId(recipe.getId());
        RecipeExecutionManager.getInstance(this).startRecipe(recipe);

        Toast.makeText(this, "「" + recipe.getName() + "」を開始しました", Toast.LENGTH_SHORT).show();

        // Return to MainActivity which displays the active recipe execution UI
        Intent intent = new Intent(this, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(intent);
        finish();
    }

    @Override
    public void onMenuClick(TrainingRecipe recipe, View anchorView) {
        String[] options = {"編集", "複製", "削除"};

        new MaterialAlertDialogBuilder(this)
                .setTitle(recipe.getName())
                .setItems(options, (dialog, which) -> {
                    switch (which) {
                        case 0: // Edit
                            openEditRecipe(recipe.getId());
                            break;
                        case 1: // Duplicate
                            recipeManager.duplicateRecipe(recipe.getId());
                            loadRecipes();
                            Toast.makeText(this, "レシピを複製しました", Toast.LENGTH_SHORT).show();
                            break;
                        case 2: // Delete
                            confirmDeleteRecipe(recipe);
                            break;
                    }
                })
                .show();
    }

    private void confirmDeleteRecipe(TrainingRecipe recipe) {
        new MaterialAlertDialogBuilder(this)
                .setTitle("レシピの削除")
                .setMessage("「" + recipe.getName() + "」を削除しますか？")
                .setPositiveButton("削除", (dialog, which) -> {
                    recipeManager.deleteRecipe(recipe.getId());
                    loadRecipes();
                    Toast.makeText(this, "レシピを削除しました", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("キャンセル", null)
                .show();
    }
}
