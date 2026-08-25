package com.example.trigger_timer.ui.adapter;

import android.content.Context;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.example.trigger_timer.R;
import com.example.trigger_timer.model.StepType;
import com.example.trigger_timer.model.TrainingStep;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.List;

public class RecipeStepEditAdapter extends RecyclerView.Adapter<RecipeStepEditAdapter.StepEditViewHolder> {

    public interface OnStepChangeListener {
        void onStepsChanged();
    }

    private final Context context;
    private final List<TrainingStep> steps = new ArrayList<>();
    private final OnStepChangeListener changeListener;

    public RecipeStepEditAdapter(Context context, OnStepChangeListener changeListener) {
        this.context = context;
        this.changeListener = changeListener;
    }

    public void setSteps(List<TrainingStep> newSteps) {
        steps.clear();
        if (newSteps != null) {
            steps.addAll(newSteps);
        }
        reindexSetNumbers();
        notifyDataSetChanged();
    }

    public List<TrainingStep> getSteps() {
        return new ArrayList<>(steps);
    }

    public void addSet(int defaultIntervalSeconds) {
        int nextSetNum = getSetCount() + 1;
        // Add SET step
        steps.add(new TrainingStep(StepType.SET, nextSetNum, 0, "セット " + nextSetNum));
        // Add REST step
        steps.add(new TrainingStep(StepType.REST, nextSetNum, defaultIntervalSeconds, "インターバル " + formatDuration(defaultIntervalSeconds)));
        reindexSetNumbers();
        notifyDataSetChanged();
        if (changeListener != null) {
            changeListener.onStepsChanged();
        }
    }

    public void removeSetAt(int setIndex) {
        if (getSetCount() <= 1) {
            Toast.makeText(context, "最低1セットは必要です", Toast.LENGTH_SHORT).show();
            return;
        }

        // Find and remove both SET and REST for this set number
        int targetSetNum = setIndex + 1;
        List<TrainingStep> toRemove = new ArrayList<>();
        for (TrainingStep s : steps) {
            if (s.getSetNumber() == targetSetNum) {
                toRemove.add(s);
            }
        }
        steps.removeAll(toRemove);
        reindexSetNumbers();
        notifyDataSetChanged();
        if (changeListener != null) {
            changeListener.onStepsChanged();
        }
    }

    public int getSetCount() {
        int count = 0;
        for (TrainingStep s : steps) {
            if (s.getType() == StepType.SET) {
                count++;
            }
        }
        return count;
    }

    private void reindexSetNumbers() {
        int setNum = 1;
        for (int i = 0; i < steps.size(); i++) {
            TrainingStep s = steps.get(i);
            s.setSetNumber(setNum);
            if (s.getType() == StepType.SET) {
                s.setTitle("セット " + setNum);
            } else if (s.getType() == StepType.REST) {
                s.setTitle("インターバル " + formatDuration(s.getDurationSeconds()));
                setNum++;
            }
        }
    }

    @NonNull
    @Override
    public StepEditViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(context).inflate(R.layout.item_recipe_step_edit, parent, false);
        return new StepEditViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull StepEditViewHolder holder, int position) {
        int setNum = position + 1;
        holder.tvStepNumber.setText("セット " + setNum);

        // Find the REST step corresponding to this set
        TrainingStep restStep = findRestStepForSet(setNum);
        int durationSec = restStep != null ? restStep.getDurationSeconds() : 120;
        holder.tvIntervalDuration.setText(formatDuration(durationSec));

        holder.btnIntervalSelector.setOnClickListener(v -> showDurationPickerDialog(restStep, holder));
        holder.btnDeleteStep.setOnClickListener(v -> removeSetAt(holder.getBindingAdapterPosition()));
    }

    @Override
    public int getItemCount() {
        return getSetCount();
    }

    private TrainingStep findRestStepForSet(int setNum) {
        for (TrainingStep s : steps) {
            if (s.getSetNumber() == setNum && s.getType() == StepType.REST) {
                return s;
            }
        }
        return null;
    }

    private void showDurationPickerDialog(TrainingStep restStep, StepEditViewHolder holder) {
        String[] options = {"30秒", "1分00秒", "1分30秒", "2分00秒", "2分30秒", "3分00秒", "4分00秒", "5分00秒", "カスタム設定..."};
        int[] secondsValues = {30, 60, 90, 120, 150, 180, 240, 300};

        new MaterialAlertDialogBuilder(context)
                .setTitle("インターバル時間の設定")
                .setItems(options, (dialog, which) -> {
                    if (which < secondsValues.length) {
                        int chosenSec = secondsValues[which];
                        applyRestDuration(restStep, chosenSec, holder);
                    } else {
                        showCustomDurationDialog(restStep, holder);
                    }
                })
                .show();
    }

    private void showCustomDurationDialog(TrainingStep restStep, StepEditViewHolder holder) {
        final EditText input = new EditText(context);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setHint("秒数を入力 (例: 75 = 1分15秒)");

        new MaterialAlertDialogBuilder(context)
                .setTitle("カスタム秒数を入力")
                .setView(input)
                .setPositiveButton("設定", (dialog, which) -> {
                    String val = input.getText().toString().trim();
                    if (!val.isEmpty()) {
                        try {
                            int sec = Integer.parseInt(val);
                            if (sec > 0 && sec <= 3600) {
                                applyRestDuration(restStep, sec, holder);
                            } else {
                                Toast.makeText(context, "1〜3600秒の間で入力してください", Toast.LENGTH_SHORT).show();
                            }
                        } catch (NumberFormatException ignored) {}
                    }
                })
                .setNegativeButton("キャンセル", null)
                .show();
    }

    private void applyRestDuration(TrainingStep restStep, int seconds, StepEditViewHolder holder) {
        if (restStep != null) {
            restStep.setDurationSeconds(seconds);
            restStep.setTitle("インターバル " + formatDuration(seconds));
        }
        holder.tvIntervalDuration.setText(formatDuration(seconds));
        if (changeListener != null) {
            changeListener.onStepsChanged();
        }
    }

    private String formatDuration(int totalSeconds) {
        int m = totalSeconds / 60;
        int s = totalSeconds % 60;
        return String.format(java.util.Locale.getDefault(), "%02d:%02d", m, s);
    }

    static class StepEditViewHolder extends RecyclerView.ViewHolder {
        final TextView tvStepNumber;
        final LinearLayout btnIntervalSelector;
        final TextView tvIntervalDuration;
        final ImageView btnDeleteStep;

        StepEditViewHolder(@NonNull View itemView) {
            super(itemView);
            tvStepNumber = itemView.findViewById(R.id.tvStepNumber);
            btnIntervalSelector = itemView.findViewById(R.id.btnIntervalSelector);
            tvIntervalDuration = itemView.findViewById(R.id.tvIntervalDuration);
            btnDeleteStep = itemView.findViewById(R.id.btnDeleteStep);
        }
    }
}
