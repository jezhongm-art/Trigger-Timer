package com.example.trigger_timer.ui.adapter;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.cardview.widget.CardView;
import androidx.recyclerview.widget.RecyclerView;

import com.example.trigger_timer.R;
import com.example.trigger_timer.ai.ChatImageStorage;
import com.example.trigger_timer.ai.ChatMessage;
import com.example.trigger_timer.model.Exercise;
import com.example.trigger_timer.model.ExerciseSetConfig;
import com.example.trigger_timer.model.FoodItem;
import com.example.trigger_timer.model.MealRecord;
import com.example.trigger_timer.model.TrainingRecipe;
import com.google.android.material.button.MaterialButton;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * RecyclerView Adapter for displaying AI chat messages, AI-proposed TrainingRecipe cards,
 * AI-proposed MealRecord cards, and retryable system error cards.
 */
public class ChatMessageAdapter extends RecyclerView.Adapter<ChatMessageAdapter.MessageViewHolder> {

    public interface OnRecipeProposalActionListener {
        void onAddRecipe(ChatMessage message, TrainingRecipe recipe);
        void onCancelRecipe(ChatMessage message, TrainingRecipe recipe);
        default void onRetryMessage(String originalUserText) {}
    }

    public interface OnMealProposalActionListener {
        void onSaveMeal(ChatMessage message, MealRecord mealRecord);
        void onEditMeal(ChatMessage message, MealRecord mealRecord);
        void onDiscardMeal(ChatMessage message, MealRecord mealRecord);
    }

    public interface OnMessageDeleteListener {
        void onMessageDeleteRequested(ChatMessage message, View anchorView);
    }

    private final List<ChatMessage> messages = new ArrayList<>();
    private final OnRecipeProposalActionListener recipeActionListener;
    private OnMealProposalActionListener mealActionListener;
    private OnMessageDeleteListener deleteListener;

    // Off-main-thread thumbnail decoding with a bounded memory cache (KB units)
    private final LruCache<String, Bitmap> bitmapCache = new LruCache<String, Bitmap>(
            Math.max(1024, Math.min((int) (Runtime.getRuntime().maxMemory() / 1024 / 8), 8192))) {
        @Override
        protected int sizeOf(String key, Bitmap bitmap) {
            return Math.max(1, bitmap.getByteCount() / 1024);
        }
    };
    private final ExecutorService imageDecodeExecutor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "chat-img-decode");
        t.setDaemon(true);
        return t;
    });
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public ChatMessageAdapter(OnRecipeProposalActionListener listener) {
        this(listener, null);
    }

    public ChatMessageAdapter(OnRecipeProposalActionListener recipeListener, OnMealProposalActionListener mealListener) {
        this.recipeActionListener = recipeListener;
        this.mealActionListener = mealListener;
    }

    public void setOnMealProposalActionListener(OnMealProposalActionListener listener) {
        this.mealActionListener = listener;
    }

    public void setOnMessageDeleteListener(OnMessageDeleteListener listener) {
        this.deleteListener = listener;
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

        // Setup delete action listeners (menu button click and long click with haptic feedback)
        if (msg.getSender() != ChatMessage.Sender.SYSTEM) {
            View.OnClickListener menuClickListener = v -> {
                if (deleteListener != null) {
                    deleteListener.onMessageDeleteRequested(msg, v);
                }
            };
            View.OnLongClickListener longClickListener = v -> {
                v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                if (deleteListener != null) {
                    deleteListener.onMessageDeleteRequested(msg, v);
                    return true;
                }
                return false;
            };

            holder.btnAiMessageMenu.setOnClickListener(menuClickListener);
            holder.btnUserMessageMenu.setOnClickListener(menuClickListener);

            holder.itemView.setOnLongClickListener(longClickListener);
            holder.layoutAiMessage.setOnLongClickListener(longClickListener);
            holder.tvAiMessageText.setOnLongClickListener(longClickListener);
            holder.layoutUserMessage.setOnLongClickListener(longClickListener);
            holder.tvUserMessageText.setOnLongClickListener(longClickListener);
        } else {
            holder.itemView.setOnLongClickListener(null);
            holder.layoutAiMessage.setOnLongClickListener(null);
            holder.tvAiMessageText.setOnLongClickListener(null);
            holder.layoutUserMessage.setOnLongClickListener(null);
            holder.tvUserMessageText.setOnLongClickListener(null);
        }

        holder.layoutAiMessage.setVisibility(View.GONE);
        holder.layoutUserMessage.setVisibility(View.GONE);
        holder.layoutSystemMessage.setVisibility(View.GONE);
        holder.layoutProposedRecipeCard.setVisibility(View.GONE);
        holder.layoutProposedMealCard.setVisibility(View.GONE);
        holder.btnRetryMessage.setVisibility(View.GONE);
        holder.ivUserAttachedPhoto.setVisibility(View.GONE);
        holder.ivUserAttachedPhoto.setTag(null);
        holder.ivUserAttachedPhoto.setImageDrawable(null);

        if (msg.getSender() == ChatMessage.Sender.USER) {
            holder.layoutUserMessage.setVisibility(View.VISIBLE);

            if (msg.hasImage()) {
                bindUserImage(holder, msg);
            }

            if (msg.getText() != null && !msg.getText().trim().isEmpty()) {
                holder.tvUserMessageText.setText(msg.getText());
                holder.tvUserMessageText.setVisibility(View.VISIBLE);
            } else if (!msg.hasImage()) {
                holder.tvUserMessageText.setText("");
                holder.tvUserMessageText.setVisibility(View.VISIBLE);
            } else {
                holder.tvUserMessageText.setVisibility(View.GONE);
            }

        } else if (msg.getSender() == ChatMessage.Sender.AI) {
            holder.layoutAiMessage.setVisibility(View.VISIBLE);
            holder.tvAiMessageText.setText(msg.getText());

            if (msg.hasProposedRecipe()) {
                if (msg.isRecipeCancelled()) {
                    holder.layoutProposedRecipeCard.setVisibility(View.GONE);
                } else {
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
            }

            // Bind Proposed Meal Card if present
            if (msg.hasProposedMealRecord() && !msg.isMealDiscarded()) {
                MealRecord meal = msg.getProposedMealRecord();
                holder.layoutProposedMealCard.setVisibility(View.VISIBLE);

                String mealTypeName = meal.getMealType() != null ? meal.getMealType().getDisplayName() : "食事";
                String dateDisplay = (meal.getDateString() != null && !meal.getDateString().isEmpty())
                        ? meal.getDateString()
                        : MealRecord.formatDateString(meal.getTimestampMs());
                holder.tvMealCardTitle.setText("【食事記録候補】 " + dateDisplay + " " + mealTypeName);

                // Food breakdown
                StringBuilder sbFoods = new StringBuilder();
                if (meal.getFoodItems() != null && !meal.getFoodItems().isEmpty()) {
                    for (FoodItem item : meal.getFoodItems()) {
                        sbFoods.append("• ").append(item.getName());
                        if (item.getPortion() != null && !item.getPortion().trim().isEmpty()) {
                            sbFoods.append(" (").append(item.getPortion()).append(")");
                        }
                        if (item.getCalories() != null) {
                            sbFoods.append(" - ").append(Math.round(item.getCalories())).append(" kcal");
                        }
                        sbFoods.append("\n");
                    }
                }
                holder.tvMealCardFoods.setText(sbFoods.toString().trim());

                // Calories
                if (meal.getCalories() != null) {
                    holder.tvMealCardCalories.setText(String.format(Locale.getDefault(), "%.0f kcal", meal.getCalories()));
                } else {
                    holder.tvMealCardCalories.setText("- kcal");
                }

                // Macros
                String pStr = meal.getProtein() != null ? String.format(Locale.getDefault(), "%.1fg", meal.getProtein()) : "-";
                String fStr = meal.getFat() != null ? String.format(Locale.getDefault(), "%.1fg", meal.getFat()) : "-";
                String cStr = meal.getCarbs() != null ? String.format(Locale.getDefault(), "%.1fg", meal.getCarbs()) : "-";
                holder.tvMealCardMacros.setText("P: " + pStr + " | F: " + fStr + " | C: " + cStr);

                // Note
                if (meal.getEstimationNote() != null && !meal.getEstimationNote().trim().isEmpty()) {
                    holder.tvMealCardNote.setText(meal.getEstimationNote());
                } else {
                    holder.tvMealCardNote.setText("※AIによる推定値です。調味料や分量により前後します。");
                }

                if (msg.isMealSaved()) {
                    holder.tvMealSavedBadge.setVisibility(View.VISIBLE);
                    holder.layoutMealActionButtons.setVisibility(View.GONE);
                } else {
                    holder.tvMealSavedBadge.setVisibility(View.GONE);
                    holder.layoutMealActionButtons.setVisibility(View.VISIBLE);

                    holder.btnMealSave.setOnClickListener(v -> {
                        if (mealActionListener != null) {
                            mealActionListener.onSaveMeal(msg, meal);
                        }
                    });

                    holder.btnMealEdit.setOnClickListener(v -> {
                        if (mealActionListener != null) {
                            mealActionListener.onEditMeal(msg, meal);
                        }
                    });

                    holder.btnMealDiscard.setOnClickListener(v -> {
                        if (mealActionListener != null) {
                            mealActionListener.onDiscardMeal(msg, meal);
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

    private void bindUserImage(MessageViewHolder holder, ChatMessage msg) {
        final String filePath = msg.getImageFilePath();
        final String base64 = msg.getImageBase64();
        final String cacheKey = (filePath != null && !filePath.isEmpty()) ? filePath : msg.getId();
        final ImageView target = holder.ivUserAttachedPhoto;

        Bitmap cached = bitmapCache.get(cacheKey);
        if (cached != null) {
            target.setImageBitmap(cached);
            target.setVisibility(View.VISIBLE);
            return;
        }

        target.setTag(cacheKey);
        target.setVisibility(View.VISIBLE);
        try {
            imageDecodeExecutor.execute(() -> {
                Bitmap bmp = null;
                try {
                    bmp = ChatImageStorage.decodeSampledFromFile(filePath, ChatImageStorage.THUMBNAIL_MAX_DIMENSION);
                    if (bmp == null) {
                        bmp = ChatImageStorage.decodeSampledFromBase64(base64, ChatImageStorage.THUMBNAIL_MAX_DIMENSION);
                    }
                } catch (Throwable ignored) {}
                if (bmp != null) {
                    bitmapCache.put(cacheKey, bmp);
                }
                final Bitmap result = bmp;
                mainHandler.post(() -> {
                    if (!cacheKey.equals(target.getTag())) return; // ViewHolder was recycled
                    if (result != null) {
                        target.setImageBitmap(result);
                    } else {
                        target.setVisibility(View.GONE);
                    }
                });
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            target.setVisibility(View.GONE); // adapter already released
        }
    }

    /** Stops background decoding and frees cached thumbnails; call from Activity.onDestroy(). */
    public void release() {
        imageDecodeExecutor.shutdownNow();
        bitmapCache.evictAll();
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
        final ImageView btnAiMessageMenu;
        final CardView layoutProposedRecipeCard;
        final TextView tvRecipeCardTitle;
        final TextView tvCardAddedBadge;
        final TextView tvRecipeCardDescription;
        final TextView tvRecipeCardExercises;
        final LinearLayout layoutCardActionButtons;
        final MaterialButton btnCardCancelRecipe;
        final MaterialButton btnCardAddRecipe;

        final CardView layoutProposedMealCard;
        final TextView tvMealCardTitle;
        final TextView tvMealSavedBadge;
        final TextView tvMealCardFoods;
        final TextView tvMealCardCalories;
        final TextView tvMealCardMacros;
        final TextView tvMealCardNote;
        final LinearLayout layoutMealActionButtons;
        final MaterialButton btnMealDiscard;
        final MaterialButton btnMealEdit;
        final MaterialButton btnMealSave;

        final LinearLayout layoutUserMessage;
        final TextView tvUserMessageText;
        final ImageView ivUserAttachedPhoto;
        final ImageView btnUserMessageMenu;

        final LinearLayout layoutSystemMessage;
        final TextView tvSystemMessageText;
        final MaterialButton btnRetryMessage;

        MessageViewHolder(@NonNull View itemView) {
            super(itemView);
            layoutAiMessage = itemView.findViewById(R.id.layoutAiMessage);
            tvAiMessageText = itemView.findViewById(R.id.tvAiMessageText);
            btnAiMessageMenu = itemView.findViewById(R.id.btnAiMessageMenu);
            layoutProposedRecipeCard = itemView.findViewById(R.id.layoutProposedRecipeCard);
            tvRecipeCardTitle = itemView.findViewById(R.id.tvRecipeCardTitle);
            tvCardAddedBadge = itemView.findViewById(R.id.tvCardAddedBadge);
            tvRecipeCardDescription = itemView.findViewById(R.id.tvRecipeCardDescription);
            tvRecipeCardExercises = itemView.findViewById(R.id.tvRecipeCardExercises);
            layoutCardActionButtons = itemView.findViewById(R.id.layoutCardActionButtons);
            btnCardCancelRecipe = itemView.findViewById(R.id.btnCardCancelRecipe);
            btnCardAddRecipe = itemView.findViewById(R.id.btnCardAddRecipe);

            layoutProposedMealCard = itemView.findViewById(R.id.layoutProposedMealCard);
            tvMealCardTitle = itemView.findViewById(R.id.tvMealCardTitle);
            tvMealSavedBadge = itemView.findViewById(R.id.tvMealSavedBadge);
            tvMealCardFoods = itemView.findViewById(R.id.tvMealCardFoods);
            tvMealCardCalories = itemView.findViewById(R.id.tvMealCardCalories);
            tvMealCardMacros = itemView.findViewById(R.id.tvMealCardMacros);
            tvMealCardNote = itemView.findViewById(R.id.tvMealCardNote);
            layoutMealActionButtons = itemView.findViewById(R.id.layoutMealActionButtons);
            btnMealDiscard = itemView.findViewById(R.id.btnMealDiscard);
            btnMealEdit = itemView.findViewById(R.id.btnMealEdit);
            btnMealSave = itemView.findViewById(R.id.btnMealSave);

            layoutUserMessage = itemView.findViewById(R.id.layoutUserMessage);
            tvUserMessageText = itemView.findViewById(R.id.tvUserMessageText);
            ivUserAttachedPhoto = itemView.findViewById(R.id.ivUserAttachedPhoto);
            btnUserMessageMenu = itemView.findViewById(R.id.btnUserMessageMenu);

            layoutSystemMessage = itemView.findViewById(R.id.layoutSystemMessage);
            tvSystemMessageText = itemView.findViewById(R.id.tvSystemMessageText);
            btnRetryMessage = itemView.findViewById(R.id.btnRetryMessage);
        }
    }
}
