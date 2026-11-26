package com.example.expensetracker.presentation.ui.fragment.chatbot;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import com.example.expensetracker.R;
import com.example.expensetracker.domain.model.ChatMessage;

import java.util.Collections;
import java.util.List;

final class ChatMessageAdapter extends RecyclerView.Adapter<ChatMessageAdapter.Row> {
    private List<ChatMessage> items = Collections.emptyList();

    void replace(List<ChatMessage> next) {
        List<ChatMessage> previous = items;
        if (previous.equals(next)) {
            return;
        }
        DiffUtil.DiffResult changes = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override
            public int getOldListSize() {
                return previous.size();
            }

            @Override
            public int getNewListSize() {
                return next.size();
            }

            @Override
            public boolean areItemsTheSame(int oldPosition, int newPosition) {
                ChatMessage old = previous.get(oldPosition);
                ChatMessage current = next.get(newPosition);
                return old.getId() == current.getId() && old.getChatSessionId() == current.getChatSessionId();
            }

            @Override
            public boolean areContentsTheSame(int oldPosition, int newPosition) {
                ChatMessage old = previous.get(oldPosition);
                ChatMessage current = next.get(newPosition);
                return old.getRole().equals(current.getRole()) && old.getContent().equals(current.getContent());
            }
        }, false);
        items = next;
        changes.dispatchUpdatesTo(this);
    }

    @NonNull
    @Override
    public Row onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Row(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_chat_message, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Row holder, int position) {
        ChatMessage message = items.get(position);
        holder.messageId = message.getId();
        if (message.isUserMessage() || message.isAssistantMessage()) {
            holder.role.setVisibility(View.VISIBLE);
            holder.role.setText(message.isUserMessage() ? R.string.chat_role_user : R.string.chat_role_assistant);
        } else {
            holder.role.setVisibility(View.GONE);
        }
        holder.content.setText(message.getContent());
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Row extends RecyclerView.ViewHolder {
        int messageId;
        private final TextView role;
        private final TextView content;

        Row(View view) {
            super(view);
            role = view.findViewById(R.id.chatMessageRole);
            content = view.findViewById(R.id.chatMessageContent);
        }
    }
}
