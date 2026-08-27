package com.example.trigger_timer.ui.adapter;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.example.trigger_timer.R;
import com.example.trigger_timer.ai.ChatMessage;

import java.util.ArrayList;
import java.util.List;

/**
 * RecyclerView Adapter for displaying AI chat messages.
 */
public class ChatMessageAdapter extends RecyclerView.Adapter<ChatMessageAdapter.MessageViewHolder> {

    private final List<ChatMessage> messages = new ArrayList<>();

    public void setMessages(List<ChatMessage> newMessages) {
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

        if (msg.getSender() == ChatMessage.Sender.USER) {
            holder.layoutUserMessage.setVisibility(View.VISIBLE);
            holder.tvUserMessageText.setText(msg.getText());
        } else if (msg.getSender() == ChatMessage.Sender.AI) {
            holder.layoutAiMessage.setVisibility(View.VISIBLE);
            holder.tvAiMessageText.setText(msg.getText());
        } else if (msg.getSender() == ChatMessage.Sender.SYSTEM) {
            holder.layoutSystemMessage.setVisibility(View.VISIBLE);
            holder.tvSystemMessageText.setText(msg.getText());
        }
    }

    @Override
    public int getItemCount() {
        return messages.size();
    }

    static class MessageViewHolder extends RecyclerView.ViewHolder {
        final LinearLayout layoutAiMessage;
        final TextView tvAiMessageText;
        final LinearLayout layoutUserMessage;
        final TextView tvUserMessageText;
        final LinearLayout layoutSystemMessage;
        final TextView tvSystemMessageText;

        MessageViewHolder(@NonNull View itemView) {
            super(itemView);
            layoutAiMessage = itemView.findViewById(R.id.layoutAiMessage);
            tvAiMessageText = itemView.findViewById(R.id.tvAiMessageText);
            layoutUserMessage = itemView.findViewById(R.id.layoutUserMessage);
            tvUserMessageText = itemView.findViewById(R.id.tvUserMessageText);
            layoutSystemMessage = itemView.findViewById(R.id.layoutSystemMessage);
            tvSystemMessageText = itemView.findViewById(R.id.tvSystemMessageText);
        }
    }
}
