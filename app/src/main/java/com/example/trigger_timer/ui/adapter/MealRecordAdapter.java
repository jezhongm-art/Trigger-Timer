package com.example.trigger_timer.ui.adapter;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.example.trigger_timer.R;
import com.example.trigger_timer.model.MealRecord;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * RecyclerView adapter for displaying the list of MealRecords for a selected date.
 */
public class MealRecordAdapter extends RecyclerView.Adapter<MealRecordAdapter.MealViewHolder> {

    public interface OnMealActionListener {
        void onEditMeal(MealRecord record);
        void onDeleteMeal(MealRecord record);
    }

    private final List<MealRecord> mealList = new ArrayList<>();
    private final OnMealActionListener listener;

    public MealRecordAdapter(OnMealActionListener listener) {
        this.listener = listener;
    }

    public void setMeals(List<MealRecord> meals) {
        this.mealList.clear();
        if (meals != null) {
            this.mealList.addAll(meals);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public MealViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_meal_record, parent, false);
        return new MealViewHolder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull MealViewHolder holder, int position) {
        MealRecord record = mealList.get(position);
        holder.bind(record, listener);
    }

    @Override
    public int getItemCount() {
        return mealList.size();
    }

    static class MealViewHolder extends RecyclerView.ViewHolder {
        final TextView tvMealTypeBadge;
        final TextView tvMealTime;
        final TextView tvModifiedBadge;
        final TextView tvMealName;
        final TextView tvFoodItems;
        final TextView tvCalories;
        final TextView tvProtein;
        final TextView tvFat;
        final TextView tvCarbs;
        final TextView tvEstimationNote;
        final ImageView btnEditMeal;
        final ImageView btnDeleteMeal;

        MealViewHolder(@NonNull View itemView) {
            super(itemView);
            tvMealTypeBadge = itemView.findViewById(R.id.tvMealTypeBadge);
            tvMealTime = itemView.findViewById(R.id.tvMealTime);
            tvModifiedBadge = itemView.findViewById(R.id.tvModifiedBadge);
            tvMealName = itemView.findViewById(R.id.tvMealName);
            tvFoodItems = itemView.findViewById(R.id.tvFoodItems);
            tvCalories = itemView.findViewById(R.id.tvCalories);
            tvProtein = itemView.findViewById(R.id.tvProtein);
            tvFat = itemView.findViewById(R.id.tvFat);
            tvCarbs = itemView.findViewById(R.id.tvCarbs);
            tvEstimationNote = itemView.findViewById(R.id.tvEstimationNote);
            btnEditMeal = itemView.findViewById(R.id.btnEditMeal);
            btnDeleteMeal = itemView.findViewById(R.id.btnDeleteMeal);
        }

        void bind(MealRecord record, OnMealActionListener listener) {
            tvMealTypeBadge.setText(record.getMealType().getDisplayName());
            tvMealTime.setText(MealRecord.formatTimeString(record.getTimestampMs()));
            tvModifiedBadge.setVisibility(record.isUserModified() ? View.VISIBLE : View.GONE);
            tvMealName.setText(record.getName());
            tvFoodItems.setText(record.getFoodItemsSummary());

            if (record.getCalories() != null) {
                tvCalories.setText(String.format(Locale.getDefault(), "%,d kcal", Math.round(record.getCalories())));
            } else {
                tvCalories.setText("未計算");
            }

            tvProtein.setText(record.getProtein() != null ? String.format(Locale.getDefault(), "%.1fg", record.getProtein()) : "-");
            tvFat.setText(record.getFat() != null ? String.format(Locale.getDefault(), "%.1fg", record.getFat()) : "-");
            tvCarbs.setText(record.getCarbohydrates() != null ? String.format(Locale.getDefault(), "%.1fg", record.getCarbohydrates()) : "-");

            tvEstimationNote.setText(record.getEstimationNote() != null ? "※" + record.getEstimationNote() : "※AIによる推定値です");

            btnEditMeal.setOnClickListener(v -> {
                if (listener != null) listener.onEditMeal(record);
            });

            btnDeleteMeal.setOnClickListener(v -> {
                if (listener != null) listener.onDeleteMeal(record);
            });
        }
    }
}
