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
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.trigger_timer.R;
import com.example.trigger_timer.ai.GeminiClient;
import com.example.trigger_timer.manager.GeminiKeyManager;
import com.example.trigger_timer.model.ApiKeyEntry;
import com.example.trigger_timer.ui.adapter.ApiKeyAdapter;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.List;

/**
 * Settings dialog for managing multiple Gemini API keys:
 * registration, display name customization, masking, reordering,
 * testing, deletion, and active key selection.
 */
public class GeminiSettingsDialog extends Dialog {

    public interface OnApiKeyChangedListener {
        void onApiKeyChanged(boolean hasValidKey);
    }

    private final GeminiKeyManager keyManager;
    private final GeminiClient geminiClient;
    private final OnApiKeyChangedListener listener;

    private TextView tvActiveKeySummary;
    private LinearLayout layoutEmptyKeys;
    private RecyclerView rvApiKeyList;
    private MaterialButton btnAddNewKey;
    private MaterialButton btnCloseSettings;
    private ApiKeyAdapter adapter;

    public GeminiSettingsDialog(@NonNull Context context, OnApiKeyChangedListener listener) {
        super(context);
        this.keyManager = GeminiKeyManager.getInstance(context);
        this.geminiClient = new GeminiClient(context);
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
                    (int) (getContext().getResources().getDisplayMetrics().widthPixels * 0.94),
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            );
        }

        tvActiveKeySummary = findViewById(R.id.tvActiveKeySummary);
        layoutEmptyKeys = findViewById(R.id.layoutEmptyKeys);
        rvApiKeyList = findViewById(R.id.rvApiKeyList);
        btnAddNewKey = findViewById(R.id.btnAddNewKey);
        btnCloseSettings = findViewById(R.id.btnCloseSettings);

        rvApiKeyList.setLayoutManager(new LinearLayoutManager(getContext()));
        adapter = new ApiKeyAdapter(getContext(), keyManager, new ApiKeyAdapter.OnApiKeyActionListener() {
            @Override
            public void onSetActive(ApiKeyEntry entry) {
                keyManager.setActiveKey(entry.getId());
                refreshList();
                notifyChanged();
            }

            @Override
            public void onToggleEnabled(ApiKeyEntry entry, boolean isEnabled) {
                keyManager.setKeyEnabled(entry.getId(), isEnabled);
                refreshList();
                notifyChanged();
            }

            @Override
            public void onMoveUp(ApiKeyEntry entry) {
                if (keyManager.moveKeyUp(entry.getId())) {
                    refreshList();
                }
            }

            @Override
            public void onMoveDown(ApiKeyEntry entry) {
                if (keyManager.moveKeyDown(entry.getId())) {
                    refreshList();
                }
            }

            @Override
            public void onTestKey(ApiKeyEntry entry, TextView tvResult, MaterialButton btnTest) {
                String rawKey = keyManager.getOrDecryptKey(entry);
                if (rawKey == null || rawKey.isEmpty()) {
                    tvResult.setVisibility(View.VISIBLE);
                    tvResult.setText("キーの復号に失敗しました。");
                    tvResult.setTextColor(getContext().getColor(R.color.accent_red));
                    return;
                }

                btnTest.setEnabled(false);
                tvResult.setVisibility(View.VISIBLE);
                tvResult.setText("接続確認中...");
                tvResult.setTextColor(getContext().getColor(R.color.text_secondary));

                geminiClient.testConnection(rawKey, new GeminiClient.TestConnectionCallback() {
                    @Override
                    public void onSuccess(String message) {
                        btnTest.setEnabled(true);
                        tvResult.setText("接続成功（正常に利用可能です）");
                        tvResult.setTextColor(getContext().getColor(R.color.accent_green));
                    }

                    @Override
                    public void onError(int httpStatusCode, String message) {
                        btnTest.setEnabled(true);
                        tvResult.setText(message);
                        tvResult.setTextColor(getContext().getColor(R.color.accent_red));
                    }
                });
            }

            @Override
            public void onEditKey(ApiKeyEntry entry) {
                showAddOrEditKeyDialog(entry);
            }

            @Override
            public void onDeleteKey(ApiKeyEntry entry) {
                new MaterialAlertDialogBuilder(getContext())
                        .setTitle("APIキーの削除")
                        .setMessage("「" + entry.getName() + "」を削除しますか？")
                        .setPositiveButton("削除", (dialog, which) -> {
                            keyManager.deleteKey(entry.getId());
                            refreshList();
                            notifyChanged();
                            Toast.makeText(getContext(), "キーを削除しました", Toast.LENGTH_SHORT).show();
                        })
                        .setNegativeButton("キャンセル", null)
                        .show();
            }
        });
        rvApiKeyList.setAdapter(adapter);

        btnAddNewKey.setOnClickListener(v -> showAddOrEditKeyDialog(null));
        btnCloseSettings.setOnClickListener(v -> dismiss());

        refreshList();
    }

    private void refreshList() {
        List<ApiKeyEntry> keys = keyManager.getAllKeys();
        ApiKeyEntry active = keyManager.getActiveKeyEntry();

        if (keys.isEmpty()) {
            layoutEmptyKeys.setVisibility(View.VISIBLE);
            rvApiKeyList.setVisibility(View.GONE);
            tvActiveKeySummary.setText("未設定（キーを登録してください）");
            tvActiveKeySummary.setTextColor(getContext().getColor(R.color.accent_orange));
        } else {
            layoutEmptyKeys.setVisibility(View.GONE);
            rvApiKeyList.setVisibility(View.VISIBLE);

            if (active != null) {
                String raw = keyManager.getOrDecryptKey(active);
                String masked = ApiKeyEntry.getMaskedKey(raw);
                tvActiveKeySummary.setText(active.getName() + " (" + masked + ")");
                tvActiveKeySummary.setTextColor(getContext().getColor(R.color.accent_cyan));
            } else {
                tvActiveKeySummary.setText("有効なキーがありません");
                tvActiveKeySummary.setTextColor(getContext().getColor(R.color.accent_orange));
            }
        }

        String activeId = (active != null) ? active.getId() : null;
        adapter.setItems(keys, activeId);
    }

    private void notifyChanged() {
        if (listener != null) {
            listener.onApiKeyChanged(keyManager.hasValidKey());
        }
    }

    /**
     * Sub-dialog for adding a new key or editing an existing one.
     */
    private void showAddOrEditKeyDialog(ApiKeyEntry existingEntry) {
        Dialog subDialog = new Dialog(getContext());
        subDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        View view = LayoutInflater.from(getContext()).inflate(R.layout.dialog_add_edit_api_key, null);
        subDialog.setContentView(view);

        if (subDialog.getWindow() != null) {
            subDialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            subDialog.getWindow().setLayout(
                    (int) (getContext().getResources().getDisplayMetrics().widthPixels * 0.90),
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            );
        }

        TextView tvTitle = view.findViewById(R.id.tvAddEditTitle);
        EditText etName = view.findViewById(R.id.etInputKeyName);
        EditText etRawKey = view.findViewById(R.id.etInputRawKey);
        ImageView btnToggleVis = view.findViewById(R.id.btnInputToggleVisibility);
        MaterialButton btnTest = view.findViewById(R.id.btnTestInputKey);
        TextView tvTestResult = view.findViewById(R.id.tvInputTestResult);
        MaterialButton btnCancel = view.findViewById(R.id.btnInputCancel);
        MaterialButton btnSave = view.findViewById(R.id.btnInputSave);

        final boolean isEdit = (existingEntry != null);
        tvTitle.setText(isEdit ? "APIキーを編集" : "APIキーを追加");

        if (isEdit) {
            etName.setText(existingEntry.getName());
            String raw = keyManager.getOrDecryptKey(existingEntry);
            if (raw != null) {
                etRawKey.setText(raw);
            }
        } else {
            int nextNum = keyManager.getAllKeys().size() + 1;
            etName.setText("Key " + nextNum);
        }

        final boolean[] isPasswordVisible = {false};
        btnToggleVis.setOnClickListener(v -> {
            isPasswordVisible[0] = !isPasswordVisible[0];
            if (isPasswordVisible[0]) {
                etRawKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
                btnToggleVis.setImageResource(R.drawable.ic_visibility_off);
            } else {
                etRawKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
                btnToggleVis.setImageResource(R.drawable.ic_visibility);
            }
            etRawKey.setSelection(etRawKey.getText().length());
        });

        btnTest.setOnClickListener(v -> {
            String testKey = etRawKey.getText().toString().trim();
            if (testKey.isEmpty()) {
                Toast.makeText(getContext(), "APIキーを入力してください", Toast.LENGTH_SHORT).show();
                return;
            }

            btnTest.setEnabled(false);
            tvTestResult.setVisibility(View.VISIBLE);
            tvTestResult.setText("接続確認中...");
            tvTestResult.setTextColor(getContext().getColor(R.color.text_secondary));

            geminiClient.testConnection(testKey, new GeminiClient.TestConnectionCallback() {
                @Override
                public void onSuccess(String message) {
                    btnTest.setEnabled(true);
                    tvTestResult.setText("接続成功（正常）");
                    tvTestResult.setTextColor(getContext().getColor(R.color.accent_green));
                }

                @Override
                public void onError(int httpStatusCode, String message) {
                    btnTest.setEnabled(true);
                    tvTestResult.setText(message);
                    tvTestResult.setTextColor(getContext().getColor(R.color.accent_red));
                }
            });
        });

        btnSave.setOnClickListener(v -> {
            String inputName = etName.getText().toString().trim();
            String inputKey = etRawKey.getText().toString().trim();

            if (inputName.isEmpty()) {
                inputName = isEdit ? existingEntry.getName() : "Key " + (keyManager.getAllKeys().size() + 1);
            }

            if (!isEdit && inputKey.isEmpty()) {
                Toast.makeText(getContext(), "APIキーを入力してください", Toast.LENGTH_SHORT).show();
                return;
            }

            boolean success;
            if (isEdit) {
                success = keyManager.updateKey(existingEntry.getId(), inputName, inputKey.isEmpty() ? null : inputKey);
            } else {
                success = keyManager.addKey(inputName, inputKey);
            }

            if (success) {
                Toast.makeText(getContext(), isEdit ? "キーを更新しました" : "APIキーを追加しました", Toast.LENGTH_SHORT).show();
                refreshList();
                notifyChanged();
                subDialog.dismiss();
            } else {
                Toast.makeText(getContext(), "キーの暗号化保存に失敗しました", Toast.LENGTH_SHORT).show();
            }
        });

        btnCancel.setOnClickListener(v -> subDialog.dismiss());
        subDialog.show();
    }
}
