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
import com.example.trigger_timer.ai.GeminiChatManager;
import com.example.trigger_timer.ai.RecipeContextProvider;
import com.example.trigger_timer.model.TrainingRecipe;
import com.example.trigger_timer.ui.adapter.ChatMessageAdapter;
import com.example.trigger_timer.ui.dialog.GeminiSettingsDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

public class AiChatActivity extends AppCompatActivity implements GeminiChatManager.ChatListener {

    private ImageView btnBack;
    private TextView tvActiveContextSummary;
    private ImageView btnClearHistory;
    private ImageView btnGeminiSettings;
    private CardView cardApiKeyBanner;
    private MaterialButton btnSetupApiKeyBanner;
    private RecyclerView rvChatMessages;
    private LinearLayout layoutLoadingBar;
    private EditText etMessageInput;
    private ImageView btnSendMessage;

    private GeminiChatManager chatManager;
    private ChatMessageAdapter chatAdapter;
    private RecipeContextProvider contextProvider;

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

        chatManager = new GeminiChatManager(this);
        contextProvider = new RecipeContextProvider(this);

        initViews();
        setupRecyclerView();
        setupListeners();
        updateApiKeyBanner();
        updateContextSummary();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateApiKeyBanner();
        updateContextSummary();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (chatManager != null) {
            chatManager.removeListener(this);
        }
    }

    private void initViews() {
        btnBack = findViewById(R.id.btnBack);
        tvActiveContextSummary = findViewById(R.id.tvActiveContextSummary);
        btnClearHistory = findViewById(R.id.btnClearHistory);
        btnGeminiSettings = findViewById(R.id.btnGeminiSettings);
        cardApiKeyBanner = findViewById(R.id.cardApiKeyBanner);
        btnSetupApiKeyBanner = findViewById(R.id.btnSetupApiKeyBanner);
        rvChatMessages = findViewById(R.id.rvChatMessages);
        layoutLoadingBar = findViewById(R.id.layoutLoadingBar);
        etMessageInput = findViewById(R.id.etMessageInput);
        btnSendMessage = findViewById(R.id.btnSendMessage);
    }

    private void setupRecyclerView() {
        chatAdapter = new ChatMessageAdapter();
        LinearLayoutManager layoutManager = new LinearLayoutManager(this);
        layoutManager.setStackFromEnd(true);
        rvChatMessages.setLayoutManager(layoutManager);
        rvChatMessages.setAdapter(chatAdapter);

        chatAdapter.setMessages(chatManager.getMessageHistory());
        chatManager.addListener(this);
    }

    private void setupListeners() {
        btnBack.setOnClickListener(v -> finish());

        btnGeminiSettings.setOnClickListener(v -> openGeminiSettings());
        btnSetupApiKeyBanner.setOnClickListener(v -> openGeminiSettings());

        btnClearHistory.setOnClickListener(v -> {
            new MaterialAlertDialogBuilder(this)
                    .setTitle("会話履歴のクリア")
                    .setMessage("AIとの会話履歴をリセットしますか？")
                    .setPositiveButton("リセット", (dialog, which) -> {
                        chatManager.clearHistory();
                        chatAdapter.setMessages(chatManager.getMessageHistory());
                    })
                    .setNegativeButton("キャンセル", null)
                    .show();
        });

        btnSendMessage.setOnClickListener(v -> sendMessage());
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
        TrainingRecipe current = contextProvider.getCurrentRecipe();
        if (current != null) {
            tvActiveContextSummary.setText("参照中: " + current.getName() + " (" + current.getExercises().size() + "種目)");
        } else {
            tvActiveContextSummary.setText("全レシピ参照モード");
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
    public void onLoadingStateChanged(boolean isLoading) {
        layoutLoadingBar.setVisibility(isLoading ? View.VISIBLE : View.GONE);
        btnSendMessage.setEnabled(!isLoading);
        btnSendMessage.setAlpha(isLoading ? 0.4f : 1.0f);
    }
}
