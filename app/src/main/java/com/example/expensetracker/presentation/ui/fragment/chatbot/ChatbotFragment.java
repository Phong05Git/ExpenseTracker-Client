package com.example.expensetracker.presentation.ui.fragment.chatbot;

import android.os.Bundle;
import android.view.View;

import androidx.activity.OnBackPressedCallback;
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
    private ChatScreen screen;

    public ChatbotFragment() {
        super(R.layout.fragment_chatbot);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        ChatViewModel viewModel = new ViewModelProvider(this).get(ChatViewModel.class);
        OnBackPressedCallback back = new OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                if (screen != null) {
                    screen.closeDrawer();
                }
            }
        };
        requireActivity().getOnBackPressedDispatcher().addCallback(getViewLifecycleOwner(), back);
        screen = new ChatScreen(view, new ChatScreen.Actions() {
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
            public void reloadSessions() {
                viewModel.refreshSessions();
            }

            @Override
            public void loadMessages(int sessionId, boolean retry) {
                if (!isSelected(viewModel, sessionId)) {
                    return;
                }
                if (retry) {
                    viewModel.retryMessages();
                } else {
                    viewModel.loadOlderMessages();
                }
            }

            @Override
            public void reloadMessages() {
                viewModel.refreshMessages();
            }

            @Override
            public void sendMessage(int sessionId, String content) {
                if (isSelected(viewModel, sessionId)) {
                    viewModel.sendMessage(content);
                }
            }

            @Override
            public void reloadUnconfirmedHistory(int sessionId) {
                if (isSelected(viewModel, sessionId)) {
                    viewModel.reconcileUnconfirmedSend();
                }
            }

            @Override
            public void discardUnconfirmedDraft(int sessionId) {
                if (isSelected(viewModel, sessionId)) {
                    viewModel.discardUnconfirmedDraft();
                }
            }

            @Override
            public String draftFor(int sessionId) {
                return viewModel.draftFor(sessionId);
            }

            @Override
            public void updateDraft(int sessionId, String text) {
                viewModel.updateDraft(sessionId, text);
            }

            @Override
            public String searchQuery() {
                return viewModel.getHistoryQuery();
            }

            @Override
            public void updateSearchQuery(String query) {
                viewModel.setHistoryQuery(query);
            }
        }, () -> back.setEnabled(screen != null && screen.handlesBack()), savedInstanceState);
        viewModel.getState().observe(getViewLifecycleOwner(), state -> {
            screen.render(state);
            if (state.sessionActive() && state.sessions().status() == ChatPageState.Status.IDLE) {
                viewModel.loadNextSessions();
            }
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        screen.setVisible(!isHidden());
    }

    @Override
    public void onPause() {
        screen.setVisible(false);
        super.onPause();
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (screen != null) {
            screen.setVisible(isResumed() && !hidden);
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (screen != null) {
            screen.savePosition(outState);
        }
    }

    @Override
    public void onDestroyView() {
        screen = null;
        super.onDestroyView();
    }

    private static boolean isSelected(ChatViewModel viewModel, int sessionId) {
        ChatViewModel.State current = viewModel.getState().getValue();
        return current != null && current.sessionActive()
                && Objects.equals(current.openSessionId(), sessionId);
    }
}
