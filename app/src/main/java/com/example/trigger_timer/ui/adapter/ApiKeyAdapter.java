package com.example.trigger_timer.ui.adapter;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.RadioButton;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.widget.SwitchCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.example.trigger_timer.R;
import com.example.trigger_timer.manager.GeminiKeyManager;
import com.example.trigger_timer.model.ApiKeyEntry;
import com.google.android.material.button.MaterialButton;

import java.util.ArrayList;
import java.util.List;

/**
 * Adapter for displaying and managing registered Gemini API keys in the settings dialog.
 */
public class ApiKeyAdapter extends RecyclerView.Adapter<ApiKeyAdapter.ApiKeyViewHolder> {

    public interface OnApiKeyActionListener {
        void onSetActive(ApiKeyEntry entry);
        void onToggleEnabled(ApiKeyEntry entry, boolean isEnabled);
        void onMoveUp(ApiKeyEntry entry);
        void onMoveDown(ApiKeyEntry entry);
        void onTestKey(ApiKeyEntry entry, TextView tvResult, MaterialButton btnTest);
        void onEditKey(ApiKeyEntry entry);
        void onDeleteKey(ApiKeyEntry entry);
    }

    private final Context context;
    private final GeminiKeyManager keyManager;
    private final OnApiKeyActionListener listener;
    private final List<ApiKeyEntry> items = new ArrayList<>();
    private String activeKeyId;

    public ApiKeyAdapter(Context context, GeminiKeyManager keyManager, OnApiKeyActionListener listener) {
        this.context = context;
        this.keyManager = keyManager;
        this.listener = listener;
    }

    public void setItems(List<ApiKeyEntry> newItems, String activeKeyId) {
        this.items.clear();
        if (newItems != null) {
            this.items.addAll(newItems);
        }
        this.activeKeyId = activeKeyId;
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public ApiKeyViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_api_key_entry, parent, false);
        return new ApiKeyViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ApiKeyViewHolder holder, int position) {
        ApiKeyEntry entry = items.get(position);
        boolean isActive = entry.getId().equals(activeKeyId);

        holder.tvKeyName.setText(entry.getName());
        holder.rbActiveKey.setChecked(isActive);
        holder.tvActiveBadge.setVisibility(isActive ? View.VISIBLE : View.GONE);

        // Masked key display
        String rawKey = keyManager.getOrDecryptKey(entry);
        String masked = ApiKeyEntry.getMaskedKey(rawKey);
        holder.tvMaskedKey.setText(masked);

        // Status badge & Cooldown
        if (!entry.isEnabled()) {
            holder.tvKeyStatusBadge.setText("無効");
            holder.tvKeyStatusBadge.setTextColor(context.getColor(R.color.text_tertiary));
        } else if (entry.isCoolingDown()) {
            long remaining = entry.getRemainingCooldownSec();
            holder.tvKeyStatusBadge.setText("一時制限中 (" + remaining + "秒待機)");
            holder.tvKeyStatusBadge.setTextColor(context.getColor(R.color.accent_orange));
        } else {
            holder.tvKeyStatusBadge.setText("利用可能");
            holder.tvKeyStatusBadge.setTextColor(context.getColor(R.color.accent_green));
        }

        // Switch toggle
        holder.switchKeyEnabled.setOnCheckedChangeListener(null);
        holder.switchKeyEnabled.setChecked(entry.isEnabled());
        holder.switchKeyEnabled.setOnCheckedChangeListener((v, isChecked) -> {
            if (listener != null) {
                listener.onToggleEnabled(entry, isChecked);
            }
        });

        // Radio button to select active
        View.OnClickListener selectActiveClick = v -> {
            if (listener != null) {
                listener.onSetActive(entry);
            }
        };
        holder.rbActiveKey.setOnClickListener(selectActiveClick);
        holder.tvKeyName.setOnClickListener(selectActiveClick);

        // Reorder buttons
        holder.btnMoveUp.setEnabled(position > 0);
        holder.btnMoveUp.setAlpha(position > 0 ? 1.0f : 0.3f);
        holder.btnMoveUp.setOnClickListener(v -> {
            if (listener != null) {
                listener.onMoveUp(entry);
            }
        });

        holder.btnMoveDown.setEnabled(position < items.size() - 1);
        holder.btnMoveDown.setAlpha(position < items.size() - 1 ? 1.0f : 0.3f);
        holder.btnMoveDown.setOnClickListener(v -> {
            if (listener != null) {
                listener.onMoveDown(entry);
            }
        });

        // Test button
        holder.tvItemTestResult.setVisibility(View.GONE);
        holder.btnTestKey.setEnabled(true);
        holder.btnTestKey.setOnClickListener(v -> {
            if (listener != null) {
                listener.onTestKey(entry, holder.tvItemTestResult, holder.btnTestKey);
            }
        });

        // Edit button
        holder.btnEditKey.setOnClickListener(v -> {
            if (listener != null) {
                listener.onEditKey(entry);
            }
        });

        // Delete button
        holder.btnDeleteKey.setOnClickListener(v -> {
            if (listener != null) {
                listener.onDeleteKey(entry);
            }
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class ApiKeyViewHolder extends RecyclerView.ViewHolder {
        final RadioButton rbActiveKey;
        final TextView tvKeyName;
        final TextView tvActiveBadge;
        final SwitchCompat switchKeyEnabled;
        final TextView tvMaskedKey;
        final TextView tvKeyStatusBadge;
        final ImageView btnMoveUp;
        final ImageView btnMoveDown;
        final MaterialButton btnTestKey;
        final ImageView btnEditKey;
        final ImageView btnDeleteKey;
        final TextView tvItemTestResult;

        ApiKeyViewHolder(@NonNull View itemView) {
            super(itemView);
            rbActiveKey = itemView.findViewById(R.id.rbActiveKey);
            tvKeyName = itemView.findViewById(R.id.tvKeyName);
            tvActiveBadge = itemView.findViewById(R.id.tvActiveBadge);
            switchKeyEnabled = itemView.findViewById(R.id.switchKeyEnabled);
            tvMaskedKey = itemView.findViewById(R.id.tvMaskedKey);
            tvKeyStatusBadge = itemView.findViewById(R.id.tvKeyStatusBadge);
            btnMoveUp = itemView.findViewById(R.id.btnMoveUp);
            btnMoveDown = itemView.findViewById(R.id.btnMoveDown);
            btnTestKey = itemView.findViewById(R.id.btnTestKey);
            btnEditKey = itemView.findViewById(R.id.btnEditKey);
            btnDeleteKey = itemView.findViewById(R.id.btnDeleteKey);
            tvItemTestResult = itemView.findViewById(R.id.tvItemTestResult);
        }
    }
}
