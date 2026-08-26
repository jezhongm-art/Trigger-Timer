package com.example.trigger_timer.ui.adapter;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.example.trigger_timer.R;
import com.example.trigger_timer.model.Exercise;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class ExerciseEditAdapter extends RecyclerView.Adapter<ExerciseEditAdapter.ExerciseViewHolder> {

    public interface OnExerciseActionListener {
        void onEdit(Exercise exercise, int position);
        void onDelete(Exercise exercise, int position);
        void onChanged();
    }

    private final Context context;
    private final List<Exercise> exercises = new ArrayList<>();
    private final OnExerciseActionListener listener;

    public ExerciseEditAdapter(Context context, OnExerciseActionListener listener) {
        this.context = context;
        this.listener = listener;
    }

    public void setExercises(List<Exercise> newExercises) {
        exercises.clear();
        if (newExercises != null) {
            exercises.addAll(newExercises);
        }
        notifyDataSetChanged();
    }

    public List<Exercise> getExercises() {
        return new ArrayList<>(exercises);
    }

    public void addExercise(Exercise exercise) {
        if (exercise != null) {
            exercises.add(exercise);
            notifyItemInserted(exercises.size() - 1);
            if (listener != null) listener.onChanged();
        }
    }

    public void updateExercise(int position, Exercise exercise) {
        if (position >= 0 && position < exercises.size()) {
            exercises.set(position, exercise);
            notifyItemChanged(position);
            if (listener != null) listener.onChanged();
        }
    }

    public void removeExerciseAt(int position) {
        if (position >= 0 && position < exercises.size()) {
            exercises.remove(position);
            notifyItemRemoved(position);
            notifyItemRangeChanged(position, exercises.size() - position);
            if (listener != null) listener.onChanged();
        }
    }

    public void moveUp(int position) {
        if (position > 0 && position < exercises.size()) {
            Collections.swap(exercises, position, position - 1);
            notifyItemMoved(position, position - 1);
            notifyItemChanged(position);
            notifyItemChanged(position - 1);
            if (listener != null) listener.onChanged();
        }
    }

    public void moveDown(int position) {
        if (position >= 0 && position < exercises.size() - 1) {
            Collections.swap(exercises, position, position + 1);
            notifyItemMoved(position, position + 1);
            notifyItemChanged(position);
            notifyItemChanged(position + 1);
            if (listener != null) listener.onChanged();
        }
    }

    @NonNull
    @Override
    public ExerciseViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(context).inflate(R.layout.item_exercise_edit_card, parent, false);
        return new ExerciseViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ExerciseViewHolder holder, int position) {
        Exercise exercise = exercises.get(position);

        holder.tvExerciseIndex.setText(String.valueOf(position + 1));
        holder.tvExerciseName.setText(exercise.getName());
        holder.tvExerciseSummary.setText(exercise.getSummaryText());

        holder.btnMoveUp.setVisibility(position > 0 ? View.VISIBLE : View.INVISIBLE);
        holder.btnMoveDown.setVisibility(position < exercises.size() - 1 ? View.VISIBLE : View.INVISIBLE);

        holder.btnMoveUp.setOnClickListener(v -> moveUp(holder.getBindingAdapterPosition()));
        holder.btnMoveDown.setOnClickListener(v -> moveDown(holder.getBindingAdapterPosition()));

        holder.btnEditExercise.setOnClickListener(v -> {
            if (listener != null) {
                listener.onEdit(exercise, holder.getBindingAdapterPosition());
            }
        });

        holder.btnDeleteExercise.setOnClickListener(v -> {
            if (listener != null) {
                listener.onDelete(exercise, holder.getBindingAdapterPosition());
            }
        });

        holder.itemView.setOnClickListener(v -> {
            if (listener != null) {
                listener.onEdit(exercise, holder.getBindingAdapterPosition());
            }
        });
    }

    @Override
    public int getItemCount() {
        return exercises.size();
    }

    static class ExerciseViewHolder extends RecyclerView.ViewHolder {
        final TextView tvExerciseIndex;
        final TextView tvExerciseName;
        final TextView tvExerciseSummary;
        final ImageView btnMoveUp;
        final ImageView btnMoveDown;
        final ImageView btnEditExercise;
        final ImageView btnDeleteExercise;

        ExerciseViewHolder(@NonNull View itemView) {
            super(itemView);
            tvExerciseIndex = itemView.findViewById(R.id.tvExerciseIndex);
            tvExerciseName = itemView.findViewById(R.id.tvExerciseName);
            tvExerciseSummary = itemView.findViewById(R.id.tvExerciseSummary);
            btnMoveUp = itemView.findViewById(R.id.btnMoveUp);
            btnMoveDown = itemView.findViewById(R.id.btnMoveDown);
            btnEditExercise = itemView.findViewById(R.id.btnEditExercise);
            btnDeleteExercise = itemView.findViewById(R.id.btnDeleteExercise);
        }
    }
}
