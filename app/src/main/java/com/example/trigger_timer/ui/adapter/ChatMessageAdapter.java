package com.example.trigger_timer.ui.adapter;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.cardview.widget.CardView;
import androidx.recyclerview.widget.RecyclerView;

import com.example.trigger_timer.R;
import com.example.trigger_timer.ai.ChatMessage;
import com.example.trigger_timer.model.Exercise;
import com.example.trigger_timer.model.ExerciseSetConfig;
import com.example.trigger_timer.model.TrainingRecipe;
import com.google.android.material.button.MaterialButton;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * RecyclerView Adapter for displaying AI chat messages, AI-proposed TrainingRecipe cards,
 * and retryable system error cards.
 */
public class ChatMessageAdapter extends RecyclerView.Adapter<ChatMessageAdapter.MessageViewHolder> {

    public interface OnRecipeProposalActionListener {
        void onAddRecipe(ChatMessage message, TrainingRecipe recipe);
        void onCancelRecipe(ChatMessage message, TrainingRecipe recipe);
        default void onRetryMessage(String originalUserText) {}
    }

    private final List<ChatMessage> messages = new ArrayList<>();
    private final OnRecipeProposalActionListener recipeActionListener;

    public ChatMessageAdapter(OnRecipeProposalActionListener listener) {
        this.recipeActionListener = listener;
    }

    public void setMessages(List<ChatMessage> newMessages) {
        if (newMessages == null && messages.isEmpty()) return;
        if (newMessages != null && newMessages.size() == messages.size()) {
            boolean identical = true;
            for (int i = 0; i < messages.size(); i++) {
                if (!messages.get(i).getId().equals(newMessages.get(i).getId())) {
                    identical = false;
                    break;
                }
            }
            if (identical) return;
        }

        messages.clear();
        if (newMessages != null) {
            messages.addAll(newMessages);
        }
        notifyDataSetChanged();
    }

    public void addMessage(ChatMessage message) {
        if (message != null) {
            messages.add(message);
            notifyItemInserted(messages.size() - 1);
        }
    }

    public void updateMessage(ChatMessage message) {
        if (message == null) return;
        for (int i = 0; i < messages.size(); i++) {
            if (messages.get(i).getId().equals(message.getId())) {
                notifyItemChanged(i);
                break;
            }
        }
    }

    @NonNull
    @Override
    public MessageViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_chat_message, parent, false);
        return new MessageViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull MessageViewHolder holder, int position) {
        ChatMessage msg = messages.get(position);

        holder.layoutAiMessage.setVisibility(View.GONE);
        holder.layoutUserMessage.setVisibility(View.GONE);
        holder.layoutSystemMessage.setVisibility(View.GONE);
        holder.layoutProposedRecipeCard.setVisibility(View.GONE);
        holder.btnRetryMessage.setVisibility(View.GONE);

        if (msg.getSender() == ChatMessage.Sender.USER) {
            holder.layoutUserMessage.setVisibility(View.VISIBLE);
            holder.tvUserMessageText.setText(msg.getText());
        } else if (msg.getSender() == ChatMessage.Sender.AI) {
            holder.layoutAiMessage.setVisibility(View.VISIBLE);
            holder.tvAiMessageText.setText(msg.getText());

            if (msg.hasProposedRecipe()) {
                TrainingRecipe recipe = msg.getProposedRecipe();
                holder.layoutProposedRecipeCard.setVisibility(View.VISIBLE);
                holder.tvRecipeCardTitle.setText(recipe.getName());

                if (recipe.getDescription() != null && !recipe.getDescription().trim().isEmpty()) {
                    holder.tvRecipeCardDescription.setText(recipe.getDescription());
                    holder.tvRecipeCardDescription.setVisibility(View.VISIBLE);
                } else {
                    holder.tvRecipeCardDescription.setVisibility(View.GONE);
                }

                holder.tvRecipeCardExercises.setText(formatExercisesDetail(recipe));

                if (msg.isRecipeAdded()) {
                    holder.tvCardAddedBadge.setVisibility(View.VISIBLE);
                    holder.layoutCardActionButtons.setVisibility(View.GONE);
                } else if (msg.isRecipeCancelled()) {
                    holder.tvCardAddedBadge.setVisibility(View.GONE);
                    holder.layoutCardActionButtons.setVisibility(View.GONE);
                } else {
                    holder.tvCardAddedBadge.setVisibility(View.GONE);
                    holder.layoutCardActionButtons.setVisibility(View.VISIBLE);

                    holder.btnCardAddRecipe.setOnClickListener(v -> {
                        if (recipeActionListener != null) {
                            recipeActionListener.onAddRecipe(msg, recipe);
                        }
                    });

                    holder.btnCardCancelRecipe.setOnClickListener(v -> {
                        if (recipeActionListener != null) {
                            recipeActionListener.onCancelRecipe(msg, recipe);
                        }
                    });
                }
            }
        } else if (msg.getSender() == ChatMessage.Sender.SYSTEM) {
            holder.layoutSystemMessage.setVisibility(View.VISIBLE);
            holder.tvSystemMessageText.setText(msg.getText());

            if (msg.isRetryable() && msg.getRetryUserText() != null) {
                holder.btnRetryMessage.setVisibility(View.VISIBLE);
                holder.btnRetryMessage.setOnClickListener(v -> {
                    if (recipeActionListener != null) {
                        recipeActionListener.onRetryMessage(msg.getRetryUserText());
                    }
                });
            }
        }
    }

    private String formatExercisesDetail(TrainingRecipe recipe) {
        if (recipe == null || recipe.getExercises() == null) return "";
        StringBuilder sb = new StringBuilder();
        List<Exercise> exercises = recipe.getExercises();

        for (int i = 0; i < exercises.size(); i++) {
            Exercise ex = exercises.get(i);
            if (ex == null) continue;
            sb.append("• ").append(ex.getName()).append(" (").append(ex.getSetCount()).append("セット)\n");

            List<ExerciseSetConfig> sets = ex.getSets();
            if (sets != null && !sets.isEmpty()) {
                sb.append("  休憩: ");
                for (int s = 0; s < sets.size(); s++) {
                    ExerciseSetConfig sc = sets.get(s);
                    if (sc == null) continue;
                    int sec = sc.getIntervalAfterSeconds();
                    int m = sec / 60;
                    int secRem = sec % 60;
                    String timeStr = String.format(Locale.getDefault(), "%02d:%02d", m, secRem);
                    sb.append(timeStr);
                    if (s < sets.size() - 1) sb.append(" / ");
                }
                sb.append("\n");
            }
        }
        return sb.toString().trim();
    }

    @Override
    public int getItemCount() {
        return messages.size();
    }

    static class MessageViewHolder extends RecyclerView.ViewHolder {
        final LinearLayout layoutAiMessage;
        final TextView tvAiMessageText;
        final CardView layoutProposedRecipeCard;
        final TextView tvRecipeCardTitle;
        final TextView tvCardAddedBadge;
        final TextView tvRecipeCardDescription;
        final TextView tvRecipeCardExercises;
        final LinearLayout layoutCardActionButtons;
        final MaterialButton btnCardCancelRecipe;
        final MaterialButton btnCardAddRecipe;

        final LinearLayout layoutUserMessage;
        final TextView tvUserMessageText;

        final LinearLayout layoutSystemMessage;
        final TextView tvSystemMessageText;
        final MaterialButton btnRetryMessage;

        MessageViewHolder(@NonNull View itemView) {
            super(itemView);
            layoutAiMessage = itemView.findViewById(R.id.layoutAiMessage);
            tvAiMessageText = itemView.findViewById(R.id.tvAiMessageText);
            layoutProposedRecipeCard = itemView.findViewById(R.id.layoutProposedRecipeCard);
            tvRecipeCardTitle = itemView.findViewById(R.id.tvRecipeCardTitle);
            tvCardAddedBadge = itemView.findViewById(R.id.tvCardAddedBadge);
            tvRecipeCardDescription = itemView.findViewById(R.id.tvRecipeCardDescription);
            tvRecipeCardExercises = itemView.findViewById(R.id.tvRecipeCardExercises);
            layoutCardActionButtons = itemView.findViewById(R.id.layoutCardActionButtons);
            btnCardCancelRecipe = itemView.findViewById(R.id.btnCardCancelRecipe);
            btnCardAddRecipe = itemView.findViewById(R.id.btnCardAddRecipe);

            layoutUserMessage = itemView.findViewById(R.id.layoutUserMessage);
            tvUserMessageText = itemView.findViewById(R.id.tvUserMessageText);

            layoutSystemMessage = itemView.findViewById(R.id.layoutSystemMessage);
            tvSystemMessageText = itemView.findViewById(R.id.tvSystemMessageText);
            btnRetryMessage = itemView.findViewById(R.id.btnRetryMessage);
        }
    }
}
