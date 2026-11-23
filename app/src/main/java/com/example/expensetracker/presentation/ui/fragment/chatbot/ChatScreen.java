package com.example.expensetracker.presentation.ui.fragment.chatbot;

import android.content.Context;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.StringRes;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.expensetracker.R;
import com.example.expensetracker.domain.common.Resource;
import com.example.expensetracker.domain.model.ChatMessage;
import com.example.expensetracker.domain.model.ChatSession;
import com.example.expensetracker.presentation.viewmodel.ChatPageState;
import com.example.expensetracker.presentation.viewmodel.ChatViewModel;
import com.google.android.material.button.MaterialButton;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

final class ChatScreen {
    interface Actions {
        void createSession();
        void openSession(int sessionId);
        void loadSessions(boolean retry);
        void loadMessages(int sessionId, boolean retry);
        void sendMessage(int sessionId, String content);
    }

    private final View content;
    private final View accountStatus;
    private final HorizontalScrollView sessionScroll;
    private final LinearLayout sessionList;
    private final RecyclerView messageList;
    private final ChatMessageAdapter messages = new ChatMessageAdapter();
    private final MaterialButton create;
    private final MaterialButton send;
    private final MaterialButton moreSessions;
    private final MaterialButton moreMessages;
    private final TextView sessionsStatus;
    private final TextView messagesStatus;
    private final TextView createStatus;
    private final TextView sendStatus;
    private final EditText draft;
    private final Actions actions;
    private ChatViewModel.State rendered;

    ChatScreen(View root, Actions actions) {
        this.actions = actions;
        content = root.findViewById(R.id.chatContent);
        accountStatus = root.findViewById(R.id.chatAccountStatus);
        sessionScroll = root.findViewById(R.id.chatSessionScroll);
        sessionList = root.findViewById(R.id.chatSessions);
        messageList = root.findViewById(R.id.chatMessages);
        create = root.findViewById(R.id.chatCreateSession);
        send = root.findViewById(R.id.btnSendMessage);
        moreSessions = root.findViewById(R.id.chatMoreSessions);
        moreMessages = root.findViewById(R.id.chatMoreMessages);
        sessionsStatus = root.findViewById(R.id.chatSessionStatus);
        messagesStatus = root.findViewById(R.id.chatMessageStatus);
        createStatus = root.findViewById(R.id.chatCreateStatus);
        sendStatus = root.findViewById(R.id.chatSendStatus);
        draft = root.findViewById(R.id.etChatMessage);

        messageList.setLayoutManager(new LinearLayoutManager(root.getContext()));
        messageList.setItemAnimator(null);
        messageList.setAdapter(messages);

        create.setOnClickListener(view -> {
            if (create.isEnabled()) {
                actions.createSession();
            }
        });
        moreSessions.setOnClickListener(view -> {
            if (moreSessions.getVisibility() == View.VISIBLE) {
                    actions.loadSessions(rendered.sessions().status() == ChatPageState.Status.ERROR);
            }
        });
        moreMessages.setOnClickListener(view -> {
            if (moreMessages.getVisibility() == View.VISIBLE && rendered.openSessionId() != null) {
                    actions.loadMessages(rendered.openSessionId(),
                            rendered.messages().status() == ChatPageState.Status.ERROR);
            }
        });
        send.setOnClickListener(view -> {
            if (send.isEnabled() && rendered != null && rendered.openSessionId() != null) {
                actions.sendMessage(rendered.openSessionId(), draft.getText().toString());
            }
        });
        draft.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence text, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence text, int start, int before, int count) {
                updateComposer();
            }

            @Override
            public void afterTextChanged(Editable text) {
            }
        });
    }

    void render(ChatViewModel.State state) {
        ChatViewModel.State previous = rendered;
        rendered = state;
        boolean active = state.sessionActive();
        boolean changedSession = previous == null
                || !Objects.equals(previous.openSessionId(), state.openSessionId());
        boolean opened = active && state.openSessionId() != null;
        boolean sent = previous != null && previous.sendAction() != state.sendAction()
                && state.sendAction().getStatus() == Resource.Status.SUCCESS;
        content.setVisibility(active ? View.VISIBLE : View.GONE);
        accountStatus.setVisibility(active ? View.GONE : View.VISIBLE);

        if (!opened || changedSession || sent) {
            draft.setText(null);
        }
        if (changedSession) {
            messageList.stopScroll();
            messageList.scrollToPosition(0);
        }

        List<ChatSession> sessions = active ? state.sessions().items() : Collections.emptyList();
        if (!active || changedSession || previous == null || !previous.sessions().items().equals(sessions)) {
            renderSessions(sessions, state.openSessionId());
        }
        if (sessions.isEmpty()) {
            sessionScroll.scrollTo(0, 0);
        }

        create.setEnabled(active && state.createAction().getStatus() != Resource.Status.LOADING);
        renderAction(createStatus, state.createAction(), R.string.chat_creating);
        renderAction(sendStatus, state.sendAction(), R.string.chat_sending);
        renderPage(state.sessions(), sessionsStatus, moreSessions,
                R.string.chat_loading_sessions, R.string.chat_no_sessions, R.string.chat_more_sessions);

        if (opened) {
            int empty = state.visibleMessages().isEmpty() ? R.string.chat_no_messages : 0;
            renderPage(state.messages(), messagesStatus, moreMessages,
                    R.string.chat_loading_messages, empty, R.string.chat_more_messages);
        } else {
            setStatus(messagesStatus, messagesStatus.getContext().getText(R.string.chat_choose_session));
            moreMessages.setVisibility(View.GONE);
        }
        messages.replace(opened ? state.visibleMessages() : Collections.emptyList());
        if (sent && opened && messages.getItemCount() > 0) {
            messageList.scrollToPosition(messages.getItemCount() - 1);
        }
        updateComposer();
    }

    private void renderSessions(List<ChatSession> sessions, Integer selectedId) {
        sessionList.removeAllViews();
        Context context = sessionList.getContext();
        for (ChatSession session : sessions) {
            MaterialButton button = new MaterialButton(context, null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle);
            button.setText(session.getTitle());
            button.setAllCaps(false);
            button.setMaxWidth((int) (220 * context.getResources().getDisplayMetrics().density));
            button.setSingleLine();
            button.setEllipsize(android.text.TextUtils.TruncateAt.END);
            button.setCheckable(true);
            button.setChecked(Objects.equals(selectedId, session.getId()));
            button.setOnClickListener(view -> {
                // The next rendered state owns the checked selection.
                button.setChecked(Objects.equals(rendered.openSessionId(), session.getId()));
                actions.openSession(session.getId());
            });
            sessionList.addView(button);
        }
    }

    private void updateComposer() {
        boolean ready = rendered != null && rendered.sessionActive()
                && rendered.openSessionId() != null && !rendered.sendInFlight();
        draft.setEnabled(ready);
        send.setEnabled(ready && draft.getText().length() > 0);
    }

    private static void renderPage(ChatPageState<?> page, TextView status, MaterialButton more,
                                   @StringRes int loading, @StringRes int empty, @StringRes int next) {
        Context context = status.getContext();
        CharSequence message = switch (page.status()) {
            case LOADING -> context.getText(loading);
            case EMPTY -> empty == 0 ? null : context.getText(empty);
            case ERROR -> page.error();
            default -> null;
        };
        setStatus(status, message);
        boolean failed = page.status() == ChatPageState.Status.ERROR;
        boolean showMore = failed || (page.status() != ChatPageState.Status.LOADING && page.hasMore());
        more.setText(failed ? R.string.chat_retry : next);
        more.setVisibility(showMore ? View.VISIBLE : View.GONE);
    }

    private static void renderAction(TextView status, Resource<?> result, @StringRes int loading) {
        CharSequence message = switch (result.getStatus()) {
            case LOADING -> status.getContext().getText(loading);
            case ERROR -> result.getMessage();
            default -> null;
        };
        setStatus(status, message);
    }

    private static void setStatus(TextView view, CharSequence message) {
        view.setText(message);
        view.setVisibility(message == null ? View.GONE : View.VISIBLE);
    }
}
