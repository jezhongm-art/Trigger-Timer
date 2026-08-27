package com.example.trigger_timer.ui;

import android.os.Bundle;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.cardview.widget.CardView;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.trigger_timer.R;
import com.example.trigger_timer.ai.ChatMessage;
import com.example.trigger_timer.ai.ContextScope;
import com.example.trigger_timer.ai.GeminiChatManager;
import com.example.trigger_timer.ai.RecipeContextProvider;
import com.example.trigger_timer.manager.RecipeManager;
import com.example.trigger_timer.model.TrainingRecipe;
import com.example.trigger_timer.ui.adapter.ChatMessageAdapter;
import com.example.trigger_timer.ui.dialog.GeminiSettingsDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.List;

public class AiChatActivity extends AppCompatActivity
        implements GeminiChatManager.ChatListener, ChatMessageAdapter.OnRecipeProposalActionListener {

    private ImageView btnBack;
    private TextView tvActiveContextSummary;
    private ImageView btnClearHistory;
    private ImageView btnGeminiSettings;
    private CardView cardScopeSelector;
    private TextView tvScopeSelectorText;
    private CardView cardApiKeyBanner;
    private MaterialButton btnSetupApiKeyBanner;
    private RecyclerView rvChatMessages;
    private LinearLayout layoutLoadingBar;
    private TextView tvLoadingStatus;
    private EditText etMessageInput;
    private ImageView btnSendMessage;

    private GeminiChatManager chatManager;
    private ChatMessageAdapter chatAdapter;
    private RecipeContextProvider contextProvider;
    private RecipeManager recipeManager;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_ai_chat);

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.layoutAiChatRoot), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, Math.max(systemBars.bottom, ime.bottom));
            return insets;
        });

        // Initialize Managers (Singleton ensures Single Source of Truth)
        chatManager = GeminiChatManager.getInstance(this);
        contextProvider = new RecipeContextProvider(this);
        recipeManager = RecipeManager.getInstance(this);

        initViews();
        setupRecyclerView();
        setupListeners();

        // Immediately listen to manager events to ensure zero-latency user message rendering
        chatManager.addListener(this);

        updateApiKeyBanner();
        updateContextSummary();
    }

    @Override
    protected void onResume() {
        super.onResume();
        chatManager.addListener(this);

        // Always sync with the latest complete persistent history
        if (chatAdapter != null && chatManager != null) {
            chatAdapter.setMessages(chatManager.getMessageHistory());
            if (chatAdapter.getItemCount() > 0) {
                rvChatMessages.scrollToPosition(chatAdapter.getItemCount() - 1);
            }
        }

        updateApiKeyBanner();
        updateContextSummary();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (chatManager != null) {
            chatManager.removeListener(this);
        }
    }

    private void initViews() {
        btnBack = findViewById(R.id.btnBack);
        tvActiveContextSummary = findViewById(R.id.tvActiveContextSummary);
        btnClearHistory = findViewById(R.id.btnClearHistory);
        btnGeminiSettings = findViewById(R.id.btnGeminiSettings);
        cardScopeSelector = findViewById(R.id.cardScopeSelector);
        tvScopeSelectorText = findViewById(R.id.tvScopeSelectorText);
        cardApiKeyBanner = findViewById(R.id.cardApiKeyBanner);
        btnSetupApiKeyBanner = findViewById(R.id.btnSetupApiKeyBanner);
        rvChatMessages = findViewById(R.id.rvChatMessages);
        layoutLoadingBar = findViewById(R.id.layoutLoadingBar);
        tvLoadingStatus = findViewById(R.id.tvLoadingStatus);
        etMessageInput = findViewById(R.id.etMessageInput);
        btnSendMessage = findViewById(R.id.btnSendMessage);
    }

    private void setupRecyclerView() {
        chatAdapter = new ChatMessageAdapter(this);
        LinearLayoutManager layoutManager = new LinearLayoutManager(this);
        layoutManager.setStackFromEnd(true);
        rvChatMessages.setLayoutManager(layoutManager);
        rvChatMessages.setAdapter(chatAdapter);

        chatAdapter.setMessages(chatManager.getMessageHistory());
    }

    private void setupListeners() {
        btnBack.setOnClickListener(v -> finish());

        btnGeminiSettings.setOnClickListener(v -> openGeminiSettings());
        btnSetupApiKeyBanner.setOnClickListener(v -> openGeminiSettings());

        cardScopeSelector.setOnClickListener(v -> showScopeSelectionDialog());

        btnClearHistory.setOnClickListener(v -> {
            new MaterialAlertDialogBuilder(this)
                    .setTitle("会話履歴のクリア")
                    .setMessage("AIとの会話履歴と長期記憶をリセットしますか？")
                    .setPositiveButton("リセット", (dialog, which) -> {
                        chatManager.clearHistory();
                        chatAdapter.setMessages(chatManager.getMessageHistory());
                    })
                    .setNegativeButton("キャンセル", null)
                    .show();
        });

        btnSendMessage.setOnClickListener(v -> sendMessage());
    }

    private void showScopeSelectionDialog() {
        TrainingRecipe currentRecipe = contextProvider.getCurrentRecipe();
        List<TrainingRecipe> allRecipes = contextProvider.getAllRecipes();
        int allCount = (allRecipes != null) ? allRecipes.size() : 0;

        String currentRecipeDesc = (currentRecipe != null)
                ? "現在のレシピ (" + currentRecipe.getName() + " " + currentRecipe.getExercises().size() + "種目)"
                : "現在のレシピ (未選択)";

        String allRecipesDesc = "すべてのレシピ (全" + allCount + "件のメニューを横断参照)";

        String[] options = new String[]{currentRecipeDesc, allRecipesDesc};
        int currentSelection = (chatManager.getContextScope() == ContextScope.ALL_RECIPES) ? 1 : 0;

        new MaterialAlertDialogBuilder(this)
                .setTitle("AIの参照対象を選択")
                .setSingleChoiceItems(options, currentSelection, (dialog, which) -> {
                    ContextScope selectedScope = (which == 1) ? ContextScope.ALL_RECIPES : ContextScope.CURRENT_RECIPE;
                    chatManager.setContextScope(selectedScope);
                    updateContextSummary();
                    dialog.dismiss();
                })
                .setNegativeButton("キャンセル", null)
                .show();
    }

    private void sendMessage() {
        String input = etMessageInput.getText().toString().trim();
        if (input.isEmpty()) {
            return;
        }

        etMessageInput.setText("");
        chatManager.sendMessage(input);
    }

    private void openGeminiSettings() {
        GeminiSettingsDialog dialog = new GeminiSettingsDialog(this, hasValidKey -> {
            updateApiKeyBanner();
        });
        dialog.show();
    }

    private void updateApiKeyBanner() {
        boolean hasKey = chatManager.hasApiKey();
        cardApiKeyBanner.setVisibility(hasKey ? View.GONE : View.VISIBLE);
    }

    private void updateContextSummary() {
        ContextScope scope = chatManager.getContextScope();
        TrainingRecipe current = contextProvider.getCurrentRecipe();
        List<TrainingRecipe> allRecipes = contextProvider.getAllRecipes();
        int allCount = (allRecipes != null) ? allRecipes.size() : 0;

        if (scope == ContextScope.ALL_RECIPES) {
            String allText = "参照中: すべてのレシピ (全" + allCount + "件)";
            tvScopeSelectorText.setText(allText);
            tvActiveContextSummary.setText("全" + allCount + "件のレシピ参照モード");
        } else {
            String currentName = (current != null) ? current.getName() + " (" + current.getExercises().size() + "種目)" : "なし";
            String currentText = "参照中: 現在のレシピ (" + currentName + ")";
            tvScopeSelectorText.setText(currentText);
            tvActiveContextSummary.setText("参照中: " + (current != null ? current.getName() : "なし"));
        }
    }

    @Override
    public void onMessageAdded(ChatMessage message) {
        chatAdapter.addMessage(message);
        if (chatAdapter.getItemCount() > 0) {
            rvChatMessages.smoothScrollToPosition(chatAdapter.getItemCount() - 1);
        }
    }

    @Override
    public void onMessageUpdated(ChatMessage message) {
        chatAdapter.updateMessage(message);
    }

    @Override
    public void onLoadingStateChanged(boolean isLoading) {
        layoutLoadingBar.setVisibility(isLoading ? View.VISIBLE : View.GONE);
        tvLoadingStatus.setText("AIが回答を作成中...");
        btnSendMessage.setEnabled(!isLoading);
        btnSendMessage.setAlpha(isLoading ? 0.4f : 1.0f);
    }

    @Override
    public void onRetryStateChanged(String retryMessage) {
        if (retryMessage != null && !retryMessage.isEmpty()) {
            layoutLoadingBar.setVisibility(View.VISIBLE);
            tvLoadingStatus.setText(retryMessage);
        }
    }

    @Override
    public void onContextScopeChanged(ContextScope scope) {
        updateContextSummary();
        chatAdapter.setMessages(chatManager.getMessageHistory());
    }

    // --- OnRecipeProposalActionListener Callbacks ---

    @Override
    public void onAddRecipe(ChatMessage message, TrainingRecipe recipe) {
        if (recipe == null) return;

        // Check if recipe name already exists
        boolean nameExists = false;
        List<TrainingRecipe> all = recipeManager.getAllRecipes();
        if (all != null) {
            for (TrainingRecipe r : all) {
                if (r.getName().trim().equalsIgnoreCase(recipe.getName().trim())) {
                    nameExists = true;
                    break;
                }
            }
        }

        if (nameExists) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle("同名のレシピが存在します")
                    .setMessage("「" + recipe.getName() + "」と同名のレシピが既に存在します。新しいレシピとして追加しますか？")
                    .setPositiveButton("追加する", (dialog, which) -> {
                        executeSaveRecipe(message, recipe);
                    })
                    .setNegativeButton("キャンセル", null)
                    .show();
        } else {
            executeSaveRecipe(message, recipe);
        }
    }

    private void executeSaveRecipe(ChatMessage message, TrainingRecipe recipe) {
        recipeManager.saveRecipe(recipe);
        message.setRecipeAdded(true);
        chatManager.notifyMessageUpdated(message);

        chatManager.addSystemNotification("「" + recipe.getName() + "」をトレーニングレシピに追加しました。");
        Toast.makeText(this, "レシピを追加しました", Toast.LENGTH_SHORT).show();

        updateContextSummary();
    }

    @Override
    public void onCancelRecipe(ChatMessage message, TrainingRecipe recipe) {
        message.setRecipeCancelled(true);
        chatManager.notifyMessageUpdated(message);
    }

    @Override
    public void onRetryMessage(String originalUserText) {
        chatManager.retryMessage(originalUserText);
    }
}
