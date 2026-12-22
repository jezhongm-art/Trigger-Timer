package com.example.trigger_timer.ui;

import android.app.DatePickerDialog;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.cardview.widget.CardView;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.trigger_timer.R;
import com.example.trigger_timer.ai.ChatActionMode;
import com.example.trigger_timer.ai.ChatMessage;
import com.example.trigger_timer.ai.ContextScope;
import com.example.trigger_timer.ai.GeminiChatManager;
import com.example.trigger_timer.ai.ImageUtils;
import com.example.trigger_timer.ai.NutritionScope;
import com.example.trigger_timer.ai.RecipeContextProvider;
import com.example.trigger_timer.manager.RecipeManager;
import com.example.trigger_timer.model.MealRecord;
import com.example.trigger_timer.model.TrainingRecipe;
import com.example.trigger_timer.ui.adapter.ChatMessageAdapter;
import com.example.trigger_timer.ui.dialog.GeminiSettingsDialog;
import com.example.trigger_timer.ui.dialog.MealEditDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class AiChatActivity extends BaseTriggerActivity implements
        GeminiChatManager.ChatListener,
        ChatMessageAdapter.OnRecipeProposalActionListener,
        ChatMessageAdapter.OnMealProposalActionListener,
        ChatMessageAdapter.OnMessageDeleteListener {

    private static final String TAG = "AiChatActivity";

    private ImageView btnBack;
    private TextView tvActiveContextSummary;
    private ImageView btnOpenCalendar;
    private ImageView btnClearHistory;
    private ImageView btnGeminiSettings;
    private CardView cardScopeSelector;
    private TextView tvScopeSelectorText;
    private TextView btnModeOff;
    private TextView btnModeMeal;
    private TextView btnModeTrainingMenu;
    private TextView btnModelLite;
    private TextView btnModelAdvanced;
    private static final String KEY_SAVED_ACTION_MODE = "saved_chat_action_mode";
    private CardView cardApiKeyBanner;
    private MaterialButton btnSetupApiKeyBanner;
    private RecyclerView rvChatMessages;
    private LinearLayout layoutLoadingBar;
    private TextView tvLoadingStatus;

    private CardView layoutAttachedImagePreview;
    private ImageView ivAttachedPreview;
    private ImageView btnRemoveAttachedImage;
    private ImageView btnAttachPhoto;
    private EditText etMessageInput;
    private ImageView btnSendMessage;

    private GeminiChatManager chatManager;
    private RecipeContextProvider contextProvider;
    private RecipeManager recipeManager;
    private ChatMessageAdapter chatAdapter;

    private byte[] attachedPhotoBytes;
    private final ExecutorService imageExecutor = Executors.newSingleThreadExecutor();

    private final ActivityResultLauncher<String> photoPickerLauncher =
            registerForActivityResult(new ActivityResultContracts.GetContent(), uri -> {
                if (uri != null) {
                    processSelectedImage(uri);
                }
            });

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

        if (savedInstanceState != null && savedInstanceState.containsKey(KEY_SAVED_ACTION_MODE)) {
            try {
                ChatActionMode restored = ChatActionMode.valueOf(savedInstanceState.getString(KEY_SAVED_ACTION_MODE));
                chatManager.setChatActionMode(restored);
            } catch (Exception ignored) {}
        }
        updateActionModeUi(chatManager.getChatActionMode());
        updateModelUi(chatManager.getSelectedModel());

        updateApiKeyBanner();
        updateContextSummary();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (chatManager != null) {
            outState.putString(KEY_SAVED_ACTION_MODE, chatManager.getChatActionMode().name());
        }
    }

    private void setChatActionMode(ChatActionMode mode) {
        chatManager.setChatActionMode(mode);
        updateActionModeUi(mode);
    }

    private void updateModelUi(String model) {
        boolean isAdvanced = com.example.trigger_timer.manager.GeminiModelManager.MODEL_ADVANCED.equals(model);
        if (btnModelLite != null) {
            btnModelLite.setBackgroundResource(!isAdvanced ? R.drawable.bg_chat_mode_selected : R.drawable.bg_chat_mode_unselected);
            btnModelLite.setTextColor(ContextCompat.getColor(this, !isAdvanced ? R.color.text_primary : R.color.text_secondary));
        }
        if (btnModelAdvanced != null) {
            btnModelAdvanced.setBackgroundResource(isAdvanced ? R.drawable.bg_chat_mode_selected : R.drawable.bg_chat_mode_unselected);
            btnModelAdvanced.setTextColor(ContextCompat.getColor(this, isAdvanced ? R.color.text_primary : R.color.text_secondary));
        }
    }

    @Override
    public void onModelChanged(String model) {
        updateModelUi(model);
    }

    private void updateActionModeUi(ChatActionMode mode) {
        if (mode == null) mode = ChatActionMode.OFF;
        if (btnModeOff != null) {
            btnModeOff.setBackgroundResource(mode == ChatActionMode.OFF ? R.drawable.bg_chat_mode_selected : R.drawable.bg_chat_mode_unselected);
            btnModeOff.setTextColor(ContextCompat.getColor(this, mode == ChatActionMode.OFF ? R.color.text_primary : R.color.text_secondary));
        }
        if (btnModeMeal != null) {
            btnModeMeal.setBackgroundResource(mode == ChatActionMode.MEAL ? R.drawable.bg_chat_mode_selected : R.drawable.bg_chat_mode_unselected);
            btnModeMeal.setTextColor(ContextCompat.getColor(this, mode == ChatActionMode.MEAL ? R.color.text_primary : R.color.text_secondary));
        }
        if (btnModeTrainingMenu != null) {
            btnModeTrainingMenu.setBackgroundResource(mode == ChatActionMode.TRAINING_MENU ? R.drawable.bg_chat_mode_selected : R.drawable.bg_chat_mode_unselected);
            btnModeTrainingMenu.setTextColor(ContextCompat.getColor(this, mode == ChatActionMode.TRAINING_MENU ? R.color.text_primary : R.color.text_secondary));
        }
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
        if (chatManager != null) {
            updateModelUi(chatManager.getSelectedModel());
        }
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
        btnOpenCalendar = findViewById(R.id.btnOpenCalendar);
        btnClearHistory = findViewById(R.id.btnClearHistory);
        btnGeminiSettings = findViewById(R.id.btnGeminiSettings);
        cardScopeSelector = findViewById(R.id.cardScopeSelector);
        tvScopeSelectorText = findViewById(R.id.tvScopeSelectorText);
        btnModeOff = findViewById(R.id.btnModeOff);
        btnModeMeal = findViewById(R.id.btnModeMeal);
        btnModeTrainingMenu = findViewById(R.id.btnModeTrainingMenu);
        btnModelLite = findViewById(R.id.btnModelLite);
        btnModelAdvanced = findViewById(R.id.btnModelAdvanced);
        cardApiKeyBanner = findViewById(R.id.cardApiKeyBanner);
        btnSetupApiKeyBanner = findViewById(R.id.btnSetupApiKeyBanner);
        rvChatMessages = findViewById(R.id.rvChatMessages);
        layoutLoadingBar = findViewById(R.id.layoutLoadingBar);
        tvLoadingStatus = findViewById(R.id.tvLoadingStatus);

        layoutAttachedImagePreview = findViewById(R.id.layoutAttachedImagePreview);
        ivAttachedPreview = findViewById(R.id.ivAttachedPreview);
        btnRemoveAttachedImage = findViewById(R.id.btnRemoveAttachedImage);
        btnAttachPhoto = findViewById(R.id.btnAttachPhoto);
        etMessageInput = findViewById(R.id.etMessageInput);
        btnSendMessage = findViewById(R.id.btnSendMessage);
    }

    private void setupRecyclerView() {
        chatAdapter = new ChatMessageAdapter(this, this);
        chatAdapter.setOnMessageDeleteListener(this);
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

        if (btnOpenCalendar != null) {
            btnOpenCalendar.setOnClickListener(v -> {
                Intent intent = new Intent(this, NutritionCalendarActivity.class);
                startActivity(intent);
            });
        }

        btnGeminiSettings.setOnClickListener(v -> openGeminiSettings());
        btnSetupApiKeyBanner.setOnClickListener(v -> openGeminiSettings());

        cardScopeSelector.setOnClickListener(v -> showScopeSelectionDialog());

        if (btnModeOff != null) {
            btnModeOff.setOnClickListener(v -> setChatActionMode(ChatActionMode.OFF));
        }
        if (btnModeMeal != null) {
            btnModeMeal.setOnClickListener(v -> setChatActionMode(ChatActionMode.MEAL));
        }
        if (btnModeTrainingMenu != null) {
            btnModeTrainingMenu.setOnClickListener(v -> setChatActionMode(ChatActionMode.TRAINING_MENU));
        }
        if (btnModelLite != null) {
            btnModelLite.setOnClickListener(v -> {
                chatManager.setSelectedModel(com.example.trigger_timer.manager.GeminiModelManager.MODEL_LITE);
                updateModelUi(com.example.trigger_timer.manager.GeminiModelManager.MODEL_LITE);
            });
        }
        if (btnModelAdvanced != null) {
            btnModelAdvanced.setOnClickListener(v -> {
                chatManager.setSelectedModel(com.example.trigger_timer.manager.GeminiModelManager.MODEL_ADVANCED);
                updateModelUi(com.example.trigger_timer.manager.GeminiModelManager.MODEL_ADVANCED);
            });
        }

        // Photo attachment
        btnAttachPhoto.setOnClickListener(v -> {
            try {
                photoPickerLauncher.launch("image/*");
            } catch (Exception e) {
                Toast.makeText(this, "画像選択を起動できませんでした: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        });

        btnRemoveAttachedImage.setOnClickListener(v -> clearAttachedPhoto());

        // Ensure bottom visibility when EditText gains focus
        etMessageInput.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus && chatAdapter != null && chatAdapter.getItemCount() > 0) {
                rvChatMessages.postDelayed(() -> rvChatMessages.scrollToPosition(chatAdapter.getItemCount() - 1), 150);
            }
        });

        btnClearHistory.setOnClickListener(v -> {
            new MaterialAlertDialogBuilder(this)
                    .setTitle("会話履歴のクリア")
                    .setMessage("AIとの会話履歴と長期記憶をリセットしますか？\n(保存された食事記録は削除されません)")
                    .setPositiveButton("リセット", (dialog, which) -> {
                        chatManager.clearHistory();
                        chatAdapter.setMessages(chatManager.getMessageHistory());
                    })
                    .setNegativeButton("キャンセル", null)
                    .show();
        });

        btnSendMessage.setOnClickListener(v -> sendMessage());
    }

    private void processSelectedImage(Uri uri) {
        if (uri == null) return;
        imageExecutor.execute(() -> {
            try {
                ImageUtils.ProcessedImageResult result = ImageUtils.processImageFromUri(
                        getApplicationContext(),
                        uri,
                        ImageUtils.DEFAULT_MAX_DIMENSION,
                        ImageUtils.DEFAULT_JPEG_QUALITY
                );

                runOnUiThread(() -> {
                    attachedPhotoBytes = result.jpegBytes;
                    ivAttachedPreview.setImageBitmap(result.previewBitmap);
                    layoutAttachedImagePreview.setVisibility(View.VISIBLE);
                });
            } catch (Exception e) {
                Log.e(TAG, "Failed to process selected image", e);
                runOnUiThread(() -> {
                    Toast.makeText(this, "画像の処理に失敗しました: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private void clearAttachedPhoto() {
        attachedPhotoBytes = null;
        ivAttachedPreview.setImageDrawable(null);
        layoutAttachedImagePreview.setVisibility(View.GONE);
    }

    private void showScopeSelectionDialog() {
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        View dialogView = getLayoutInflater().inflate(R.layout.dialog_ai_context_scope, null);
        dialog.setContentView(dialogView);

        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = (int) (getResources().getDisplayMetrics().widthPixels * 0.92);
            dialog.getWindow().setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }

        TextView tvRecipeStatus = dialogView.findViewById(R.id.tvRecipeScopeStatus);
        TextView tvNutritionStatus = dialogView.findViewById(R.id.tvNutritionScopeStatus);
        View cardRecipe = dialogView.findViewById(R.id.cardScopeRecipe);
        View cardNutrition = dialogView.findViewById(R.id.cardScopeNutrition);
        View btnClose = dialogView.findViewById(R.id.btnCloseScopeDialog);

        // Populate current statuses
        ContextScope scope = chatManager.getContextScope();
        if (scope == ContextScope.NONE) {
            tvRecipeStatus.setText("参照しない (一般知識・通常会話)");
        } else if (scope == ContextScope.SELECTED_RECIPE) {
            TrainingRecipe sel = chatManager.getSelectedRecipe();
            tvRecipeStatus.setText(sel != null ? "選択中: " + sel.getName() : "レシピを選択中");
        } else {
            TrainingRecipe cur = contextProvider.getCurrentRecipe();
            tvRecipeStatus.setText(cur != null ? "現在のレシピ (" + cur.getName() + ")" : "現在のレシピ (未選択)");
        }

        NutritionScope nScope = chatManager.getNutritionScope();
        if (nScope == NutritionScope.TODAY) {
            tvNutritionStatus.setText("今日の食事記録 (本日分のみ)");
        } else if (nScope == NutritionScope.SPECIFIC_DATE && chatManager.getSelectedNutritionDate() != null) {
            tvNutritionStatus.setText("特定日: " + chatManager.getSelectedNutritionDate());
        } else {
            tvNutritionStatus.setText("参照しない (OFF)");
        }

        cardRecipe.setOnClickListener(v -> {
            dialog.dismiss();
            showRecipeScopeDialog();
        });

        cardNutrition.setOnClickListener(v -> {
            dialog.dismiss();
            showNutritionScopeDialog();
        });

        if (btnClose != null) {
            btnClose.setOnClickListener(v -> dialog.dismiss());
        }

        dialog.show();
    }

    private void showRecipeScopeDialog() {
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
                .setTitle("トレーニングレシピの参照設定")
                .setSingleChoiceItems(options, currentSelection, (dialog, which) -> {
                    dialog.dismiss();
                    if (which == 0) {
                        chatManager.setContextScope(ContextScope.CURRENT_RECIPE);
                        updateContextSummary();
                        Toast.makeText(this, "参照対象: 現在のレシピに設定しました", Toast.LENGTH_SHORT).show();
                    } else if (which == 1) {
                        chatManager.setContextScope(ContextScope.NONE);
                        updateContextSummary();
                        Toast.makeText(this, "トレーニングレシピの参照を解除しました", Toast.LENGTH_SHORT).show();
                    } else if (which == 2) {
                        showRecipePickerDialog();
                    }
                })
                .setNegativeButton("キャンセル", null)
                .show();
    }

    private void showNutritionScopeDialog() {
        NutritionScope currentScope = chatManager.getNutritionScope();
        String selectedDate = chatManager.getSelectedNutritionDate();

        String optionNone = "参照しない (OFF)";
        String optionToday = "今日の食事記録を参照 (本日分のみ)";
        String optionSpecific = (selectedDate != null)
                ? "特定日の食事記録 (" + selectedDate + ")"
                : "特定日の食事記録 (日付を選択...)";

        String[] options = new String[]{optionToday, optionSpecific, optionNone};
        int selectedIndex = 0;
        if (currentScope == NutritionScope.SPECIFIC_DATE) {
            selectedIndex = 1;
        } else if (currentScope == NutritionScope.NONE) {
            selectedIndex = 2;
        }

        new MaterialAlertDialogBuilder(this)
                .setTitle("食事記録・栄養素の参照設定")
                .setSingleChoiceItems(options, selectedIndex, (dialog, which) -> {
                    dialog.dismiss();
                    if (which == 0) {
                        chatManager.setNutritionScope(NutritionScope.TODAY, null);
                        updateContextSummary();
                        Toast.makeText(this, "AIの参照対象を「今日の食事」に設定しました", Toast.LENGTH_SHORT).show();
                    } else if (which == 1) {
                        showDatePickerForNutritionScope();
                    } else if (which == 2) {
                        chatManager.setNutritionScope(NutritionScope.NONE, null);
                        updateContextSummary();
                        Toast.makeText(this, "食事記録の参照を解除しました", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("キャンセル", null)
                .show();
    }

    private void showDatePickerForNutritionScope() {
        Calendar cal = Calendar.getInstance();
        new DatePickerDialog(this, (view, year, month, dayOfMonth) -> {
            String dateStr = String.format(Locale.US, "%04d-%02d-%02d", year, month + 1, dayOfMonth);
            chatManager.setNutritionScope(NutritionScope.SPECIFIC_DATE, dateStr);
            updateContextSummary();
            Toast.makeText(this, "AIの参照対象を「" + dateStr + "の食事」に設定しました", Toast.LENGTH_SHORT).show();
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show();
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

        if (attachedPhotoBytes != null) {
            byte[] photo = attachedPhotoBytes;
            clearAttachedPhoto();
            etMessageInput.setText("");
            chatManager.sendPhotoMessage(photo, input);
            return;
        }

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
        String recipeText;

        if (scope == ContextScope.NONE) {
            recipeText = "レシピ: なし";
        } else if (scope == ContextScope.SELECTED_RECIPE) {
            TrainingRecipe selected = chatManager.getSelectedRecipe();
            String name = (selected != null) ? selected.getName() : "未選択";
            recipeText = "レシピ: " + name;
        } else {
            TrainingRecipe current = contextProvider.getCurrentRecipe();
            String currentName = (current != null) ? current.getName() : "未選択";
            recipeText = "レシピ: " + currentName;
        }

        NutritionScope nScope = chatManager.getNutritionScope();
        String mealText;
        if (nScope == NutritionScope.TODAY) {
            mealText = "食事: 今日";
        } else if (nScope == NutritionScope.SPECIFIC_DATE && chatManager.getSelectedNutritionDate() != null) {
            mealText = "食事: " + chatManager.getSelectedNutritionDate();
        } else {
            mealText = "食事: なし";
        }

        tvScopeSelectorText.setText(recipeText + "  |  " + mealText);
        tvActiveContextSummary.setText(recipeText + " / " + mealText);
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
        if (chatAdapter.getItemCount() > 0) {
            rvChatMessages.post(() -> rvChatMessages.scrollToPosition(chatAdapter.getItemCount() - 1));
        }
    }

    @Override
    public void onLoadingStateChanged(boolean isLoading) {
        layoutLoadingBar.setVisibility(isLoading ? View.VISIBLE : View.GONE);
        tvLoadingStatus.setText("AIが回答を作成中...");
        btnSendMessage.setEnabled(!isLoading);
        etMessageInput.setEnabled(!isLoading);
        btnAttachPhoto.setEnabled(!isLoading);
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

    @Override
    public void onChatActionModeChanged(ChatActionMode mode) {
        updateActionModeUi(mode);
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
        chatManager.confirmProposedRecipe(message, recipe);
        Toast.makeText(this, "レシピを追加しました", Toast.LENGTH_SHORT).show();
        updateContextSummary();
    }

    @Override
    public void onCancelRecipe(ChatMessage message, TrainingRecipe recipe) {
        chatManager.cancelProposedRecipe(message);
    }

    @Override
    public void onRetryMessage(String originalUserText) {
        chatManager.retryMessage(originalUserText);
    }

    // --- OnMealProposalActionListener Callbacks ---

    @Override
    public void onSaveMeal(ChatMessage message, MealRecord mealRecord) {
        if (mealRecord == null) return;
        chatManager.saveProposedMeal(message, mealRecord, savedMeal -> {
            Toast.makeText(this, "食事記録に保存しました", Toast.LENGTH_SHORT).show();
            updateContextSummary();
        });
    }

    @Override
    public void onEditMeal(ChatMessage message, MealRecord mealRecord) {
        if (mealRecord == null) return;
        new MealEditDialog(this, mealRecord.getDateString(), mealRecord, false, updatedMeal -> {
            message.setProposedMealRecord(updatedMeal);
            chatManager.saveProposedMeal(message, updatedMeal, savedMeal -> {
                Toast.makeText(this, "編集した食事記録を保存しました", Toast.LENGTH_SHORT).show();
                updateContextSummary();
            });
        }).show();
    }

    @Override
    public void onDiscardMeal(ChatMessage message, MealRecord mealRecord) {
        chatManager.cancelProposedMeal(message);
        Toast.makeText(this, "食事記録候補を閉じました", Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onMessageDeleteRequested(ChatMessage message, View anchorView) {
        if (message == null || message.getSender() == ChatMessage.Sender.SYSTEM) {
            return;
        }

        new MaterialAlertDialogBuilder(this)
                .setTitle("メッセージの削除")
                .setMessage("このメッセージを削除しますか？\n（削除されたメッセージは今後のAIとの会話履歴からも除外されます）")
                .setPositiveButton("削除", (dialog, which) -> {
                    boolean success = chatManager.deleteMessage(message);
                    if (success) {
                        Toast.makeText(this, "メッセージを削除しました", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("キャンセル", null)
                .show();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        imageExecutor.shutdown();
        if (chatAdapter != null) {
            chatAdapter.release();
        }
    }
}
