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

public class AiChatActivity extends AppCompatActivity implements
        GeminiChatManager.ChatListener,
        ChatMessageAdapter.OnRecipeProposalActionListener {

    private static final String TAG = "AiChatActivity";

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
    private RecipeContextProvider contextProvider;
    private RecipeManager recipeManager;
    private ChatMessageAdapter chatAdapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_ai_chat);

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.layoutAiChatRoot), (v, insets) -> {
            Insets statusBars = insets.getInsets(WindowInsetsCompat.Type.statusBars());
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            Insets imeInsets = insets.getInsets(WindowInsetsCompat.Type.ime());
            Insets navInsets = insets.getInsets(WindowInsetsCompat.Type.navigationBars());

            int bottomPadding = Math.max(imeInsets.bottom, navInsets.bottom);
            v.setPadding(systemBars.left, statusBars.top, systemBars.right, bottomPadding);
            return insets;
        });

        chatManager = GeminiChatManager.getInstance(this);
        contextProvider = new RecipeContextProvider(this);
        recipeManager = RecipeManager.getInstance(this);

        initViews();
        setupRecyclerView();
        setupListeners();

        updateApiKeyBanner();
        updateContextSummary();
    }

    @Override
    protected void onResume() {
        super.onResume();
        chatManager.addListener(this);

        // Sync with the latest complete persistent history only if count changed
        if (chatAdapter != null && chatManager != null) {
            List<ChatMessage> history = chatManager.getMessageHistory();
            if (chatAdapter.getItemCount() != history.size()) {
                chatAdapter.setMessages(history);
                if (chatAdapter.getItemCount() > 0) {
                    rvChatMessages.scrollToPosition(chatAdapter.getItemCount() - 1);
                }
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

        // Auto-scroll when keyboard appears and shrinks RecyclerView area
        rvChatMessages.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (bottom < oldBottom && chatAdapter != null && chatAdapter.getItemCount() > 0) {
                rvChatMessages.post(() -> rvChatMessages.scrollToPosition(chatAdapter.getItemCount() - 1));
            }
        });

        chatAdapter.setMessages(chatManager.getMessageHistory());
    }

    private void setupListeners() {
        btnBack.setOnClickListener(v -> finish());

        btnGeminiSettings.setOnClickListener(v -> openGeminiSettings());
        btnSetupApiKeyBanner.setOnClickListener(v -> openGeminiSettings());

        cardScopeSelector.setOnClickListener(v -> showScopeSelectionDialog());

        // Ensure bottom visibility when EditText gains focus
        etMessageInput.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus && chatAdapter != null && chatAdapter.getItemCount() > 0) {
                rvChatMessages.postDelayed(() -> rvChatMessages.scrollToPosition(chatAdapter.getItemCount() - 1), 150);
            }
        });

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
        TrainingRecipe selectedRecipe = chatManager.getSelectedRecipe();

        String currentRecipeDesc = (currentRecipe != null)
                ? "現在のレシピ (" + currentRecipe.getName() + ")"
                : "現在のレシピ (未選択)";

        String noneDesc = "参照しない (一般知識・通常会話)";

        String selectedRecipeDesc = (selectedRecipe != null)
                ? "レシピを選択 (" + selectedRecipe.getName() + ")"
                : "レシピを選択 (全レシピから1つ選択)";

        String[] options = new String[]{currentRecipeDesc, noneDesc, selectedRecipeDesc};

        int currentSelection = 0;
        ContextScope scope = chatManager.getContextScope();
        if (scope == ContextScope.NONE) {
            currentSelection = 1;
        } else if (scope == ContextScope.SELECTED_RECIPE) {
            currentSelection = 2;
        } else {
            currentSelection = 0;
        }

        new MaterialAlertDialogBuilder(this)
                .setTitle("AIの参照対象を選択")
                .setSingleChoiceItems(options, currentSelection, (dialog, which) -> {
                    dialog.dismiss();
                    if (which == 0) {
                        chatManager.setContextScope(ContextScope.CURRENT_RECIPE);
                        updateContextSummary();
                    } else if (which == 1) {
                        chatManager.setContextScope(ContextScope.NONE);
                        updateContextSummary();
                    } else if (which == 2) {
                        showRecipePickerDialog();
                    }
                })
                .setNegativeButton("キャンセル", null)
                .show();
    }

    private void showRecipePickerDialog() {
        List<TrainingRecipe> allRecipes = recipeManager.getAllRecipes();
        if (allRecipes == null || allRecipes.isEmpty()) {
            Toast.makeText(this, "保存されているレシピがありません。レシピを作成してください。", Toast.LENGTH_SHORT).show();
            chatManager.setContextScope(ContextScope.NONE);
            updateContextSummary();
            return;
        }

        String[] names = new String[allRecipes.size()];
        int selectedIndex = 0;
        String currentSelectedId = chatManager.getSelectedRecipeId();

        for (int i = 0; i < allRecipes.size(); i++) {
            TrainingRecipe r = allRecipes.get(i);
            names[i] = r.getName() + " (" + r.getExercises().size() + "種目 / " + r.getTotalSets() + "セット)";
            if (r.getId().equals(currentSelectedId)) {
                selectedIndex = i;
            }
        }

        new MaterialAlertDialogBuilder(this)
                .setTitle("参照するレシピを選択")
                .setSingleChoiceItems(names, selectedIndex, (dialog, which) -> {
                    TrainingRecipe chosen = allRecipes.get(which);
                    chatManager.setSelectedRecipe(chosen.getId());
                    updateContextSummary();
                    Toast.makeText(this, "参照対象: 「" + chosen.getName() + "」に設定しました", Toast.LENGTH_SHORT).show();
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

        if (scope == ContextScope.NONE) {
            tvScopeSelectorText.setText("参照: なし (一般会話)");
            tvActiveContextSummary.setText("参照: なし (一般知識モード)");
        } else if (scope == ContextScope.SELECTED_RECIPE) {
            TrainingRecipe selected = chatManager.getSelectedRecipe();
            String name = (selected != null) ? selected.getName() : "未選択";
            tvScopeSelectorText.setText("参照: " + name);
            tvActiveContextSummary.setText("参照: " + name + " (選択レシピ)");
        } else {
            TrainingRecipe current = contextProvider.getCurrentRecipe();
            String currentName = (current != null) ? current.getName() : "未選択";
            tvScopeSelectorText.setText("参照: 現在のレシピ (" + currentName + ")");
            tvActiveContextSummary.setText("参照: " + currentName + " (現在のレシピ)");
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
        etMessageInput.setEnabled(!isLoading);
    }

    @Override
    public void onHistoryReloaded() {
        chatAdapter.setMessages(chatManager.getMessageHistory());
        if (chatAdapter.getItemCount() > 0) {
            rvChatMessages.scrollToPosition(chatAdapter.getItemCount() - 1);
        }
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
