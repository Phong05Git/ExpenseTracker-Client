package com.example.expensetracker.presentation.ui.fragment.chatbot;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

import com.example.expensetracker.R;
import com.google.android.material.button.MaterialButton;

import java.util.function.IntConsumer;

final class ChatSessionAdapter extends ListAdapter<ChatSessionAdapter.Item, ChatSessionAdapter.Row> {
    record Item(int id, String title, boolean selected) {}

    private final IntConsumer select;

    ChatSessionAdapter(IntConsumer select) {
        super(new DiffUtil.ItemCallback<>() {
            @Override
            public boolean areItemsTheSame(@NonNull Item oldItem, @NonNull Item newItem) {
                return oldItem.id() == newItem.id();
            }

            @Override
            public boolean areContentsTheSame(@NonNull Item oldItem, @NonNull Item newItem) {
                return oldItem.equals(newItem);
            }
        });
        this.select = select;
    }

    @NonNull
    @Override
    public Row onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        MaterialButton button = (MaterialButton) LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_chat_session, parent, false);
        Row row = new Row(button);
        button.setOnClickListener(view -> {
            int position = row.getBindingAdapterPosition();
            if (position != RecyclerView.NO_POSITION) {
                select.accept(getItem(position).id());
            }
        });
        return row;
    }

    @Override
    public void onBindViewHolder(@NonNull Row row, int position) {
        Item item = getItem(position);
        row.button.setText(item.title());
        row.button.setChecked(item.selected());
    }

    static final class Row extends RecyclerView.ViewHolder {
        private final MaterialButton button;

        Row(MaterialButton button) {
            super(button);
            this.button = button;
        }
    }
}
