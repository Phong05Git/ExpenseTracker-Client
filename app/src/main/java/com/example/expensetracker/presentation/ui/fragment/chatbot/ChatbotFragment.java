package com.example.expensetracker.presentation.ui.fragment.chatbot;

import android.os.Bundle;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.example.expensetracker.R;
import com.example.expensetracker.presentation.viewmodel.ChatPageState;
import com.example.expensetracker.presentation.viewmodel.ChatViewModel;

import java.util.Objects;

import dagger.hilt.android.AndroidEntryPoint;

@AndroidEntryPoint
public final class ChatbotFragment extends Fragment {
    public ChatbotFragment() {
        super(R.layout.fragment_chatbot);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        ChatViewModel viewModel = new ViewModelProvider(this).get(ChatViewModel.class);
        ChatScreen screen = new ChatScreen(view, new ChatScreen.Actions() {
            @Override
            public void createSession() {
                viewModel.createSession(null);
            }

            @Override
            public void openSession(int sessionId) {
                ChatViewModel.State current = viewModel.getState().getValue();
                if (current != null && current.sessions().items().stream()
                        .anyMatch(session -> session.getId() == sessionId)) {
                    viewModel.openSession(sessionId);
                }
            }

            @Override
            public void loadSessions(boolean retry) {
                if (retry) {
                    viewModel.retrySessions();
                } else {
                    viewModel.loadNextSessions();
                }
            }

            @Override
            public void loadMessages(int sessionId, boolean retry) {
                if (!isSelected(viewModel, sessionId)) {
                    return;
                }
                if (retry) {
                    viewModel.retryMessages();
                } else {
                    viewModel.loadNextMessages();
                }
            }

            @Override
            public void sendMessage(int sessionId, String content) {
                if (isSelected(viewModel, sessionId)) {
                    viewModel.sendMessage(content);
                }
            }
        });
        viewModel.getState().observe(getViewLifecycleOwner(), state -> {
            screen.render(state);
            if (state.sessionActive() && state.sessions().status() == ChatPageState.Status.IDLE) {
                viewModel.loadNextSessions();
            }
        });
    }

    private static boolean isSelected(ChatViewModel viewModel, int sessionId) {
        ChatViewModel.State current = viewModel.getState().getValue();
        return current != null && current.sessionActive()
                && Objects.equals(current.openSessionId(), sessionId);
    }
}
