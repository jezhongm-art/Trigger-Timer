package com.example.trigger_timer.ui.dialog;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.Window;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.example.trigger_timer.R;
import com.example.trigger_timer.ai.GeminiClient;
import com.example.trigger_timer.manager.ApiKeyManager;
import com.google.android.material.button.MaterialButton;

/**
 * Dialog for entering, testing, updating, and removing the Gemini API key securely.
 */
public class GeminiSettingsDialog extends Dialog {

    public interface OnApiKeyChangedListener {
        void onApiKeyChanged(boolean hasValidKey);
    }

    private final ApiKeyManager apiKeyManager;
    private final GeminiClient geminiClient;
    private final OnApiKeyChangedListener listener;

    private EditText etApiKey;
    private ImageView btnToggleVisibility;
    private TextView tvApiKeyStatus;
    private MaterialButton btnTestApiKey;
    private TextView tvTestResult;
    private MaterialButton btnDeleteApiKey;
    private MaterialButton btnCancelApiKey;
    private MaterialButton btnSaveApiKey;

    private boolean isPasswordVisible = false;

    public GeminiSettingsDialog(@NonNull Context context, OnApiKeyChangedListener listener) {
        super(context);
        this.apiKeyManager = ApiKeyManager.getInstance(context);
        this.geminiClient = new GeminiClient();
        this.listener = listener;
        initView();
    }

    private void initView() {
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        View view = LayoutInflater.from(getContext()).inflate(R.layout.dialog_gemini_settings, null);
        setContentView(view);

        if (getWindow() != null) {
            getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            getWindow().setLayout(
                    (int) (getContext().getResources().getDisplayMetrics().widthPixels * 0.90),
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            );
        }

        etApiKey = findViewById(R.id.etApiKey);
        btnToggleVisibility = findViewById(R.id.btnToggleVisibility);
        tvApiKeyStatus = findViewById(R.id.tvApiKeyStatus);
        btnTestApiKey = findViewById(R.id.btnTestApiKey);
        tvTestResult = findViewById(R.id.tvTestResult);
        btnDeleteApiKey = findViewById(R.id.btnDeleteApiKey);
        btnCancelApiKey = findViewById(R.id.btnCancelApiKey);
        btnSaveApiKey = findViewById(R.id.btnSaveApiKey);

        updateStatusUi();

        btnToggleVisibility.setOnClickListener(v -> {
            isPasswordVisible = !isPasswordVisible;
            if (isPasswordVisible) {
                etApiKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
                btnToggleVisibility.setImageResource(R.drawable.ic_visibility_off);
            } else {
                etApiKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
                btnToggleVisibility.setImageResource(R.drawable.ic_visibility);
            }
            etApiKey.setSelection(etApiKey.getText().length());
        });

        btnTestApiKey.setOnClickListener(v -> {
            String testKey = etApiKey.getText().toString().trim();
            if (testKey.isEmpty()) {
                Toast.makeText(getContext(), "APIキーを入力してください", Toast.LENGTH_SHORT).show();
                return;
            }

            btnTestApiKey.setEnabled(false);
            tvTestResult.setVisibility(View.VISIBLE);
            tvTestResult.setText("接続確認中...");
            tvTestResult.setTextColor(getContext().getColor(R.color.text_secondary));

            geminiClient.testConnection(testKey, new GeminiClient.TestConnectionCallback() {
                @Override
                public void onSuccess(String message) {
                    btnTestApiKey.setEnabled(true);
                    tvTestResult.setText("接続成功（正常に利用可能です）");
                    tvTestResult.setTextColor(getContext().getColor(R.color.accent_green));
                }

                @Override
                public void onError(int httpStatusCode, String message) {
                    btnTestApiKey.setEnabled(true);
                    tvTestResult.setText(message);
                    tvTestResult.setTextColor(getContext().getColor(R.color.accent_red));
                }
            });
        });

        btnSaveApiKey.setOnClickListener(v -> {
            String inputKey = etApiKey.getText().toString().trim();
            if (inputKey.isEmpty()) {
                Toast.makeText(getContext(), "APIキーを入力してください", Toast.LENGTH_SHORT).show();
                return;
            }

            boolean saved = apiKeyManager.saveApiKey(inputKey);
            if (saved) {
                Toast.makeText(getContext(), "Gemini APIキーを保存しました", Toast.LENGTH_SHORT).show();
                if (listener != null) {
                    listener.onApiKeyChanged(true);
                }
                dismiss();
            } else {
                Toast.makeText(getContext(), "APIキーの暗号化保存に失敗しました", Toast.LENGTH_SHORT).show();
            }
        });

        btnDeleteApiKey.setOnClickListener(v -> {
            apiKeyManager.clearApiKey();
            Toast.makeText(getContext(), "APIキーを削除しました", Toast.LENGTH_SHORT).show();
            if (listener != null) {
                listener.onApiKeyChanged(false);
            }
            dismiss();
        });

        btnCancelApiKey.setOnClickListener(v -> dismiss());
    }

    private void updateStatusUi() {
        boolean hasKey = apiKeyManager.hasApiKey();
        if (hasKey) {
            tvApiKeyStatus.setText("登録済み (接続可能)");
            tvApiKeyStatus.setTextColor(getContext().getColor(R.color.accent_green));
            btnDeleteApiKey.setVisibility(View.VISIBLE);
            etApiKey.setText(apiKeyManager.getApiKey());
        } else {
            tvApiKeyStatus.setText("未設定");
            tvApiKeyStatus.setTextColor(getContext().getColor(R.color.accent_orange));
            btnDeleteApiKey.setVisibility(View.GONE);
            etApiKey.setText("");
        }
    }
}
