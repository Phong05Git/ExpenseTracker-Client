package com.example.expensetracker.presentation.ui.fragment.chatbot;

import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.expensetracker.R;
import com.example.expensetracker.domain.common.Resource;
import com.example.expensetracker.domain.model.ChatMessage;
import com.example.expensetracker.domain.model.ChatSession;
import com.example.expensetracker.presentation.viewmodel.ChatPageState;
import com.example.expensetracker.presentation.viewmodel.ChatViewModel;
import com.google.android.material.button.MaterialButton;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

final class ChatScreen {
    interface Actions {
        void createSession();
        void openSession(int sessionId);
        void loadSessions(boolean retry);
        void reloadSessions();
        void loadMessages(int sessionId, boolean retry);
        void reloadMessages();
        void sendMessage(int sessionId, String content);
        void reloadUnconfirmedHistory(int sessionId);
        void discardUnconfirmedDraft(int sessionId);
        String draftFor(int sessionId);
        void updateDraft(int sessionId, String text);
        String searchQuery();
        void updateSearchQuery(String query);
    }

    private static final int PREFETCH_ROWS = 3;
    private static final String SAVED_SESSION = "chat.anchor.session";
    private static final String SAVED_MESSAGE = "chat.anchor.message";
    private static final String SAVED_OFFSET = "chat.anchor.offset";

    private record Anchor(int messageId, int offset) {}

    private final DrawerLayout drawer;
    private final View panel;
    private final View openHistory;
    private final View content;
    private final View accountStatus;
    private final RecyclerView sessionList;
    private final RecyclerView messageList;
    private final ChatSessionAdapter sessions;
    private final ChatMessageAdapter messages = new ChatMessageAdapter();
    private final LinearLayoutManager messageLayout;
    private final View create;
    private final View createInDrawer;
    private final MaterialButton send;
    private final MaterialButton retrySessions;
    private final MaterialButton retryMessages;
    private final View sessionsProgress;
    private final View sendRecovery;
    private final MaterialButton reloadHistory;
    private final TextView sessionsStatus;
    private final TextView messagesStatus;
    private final TextView createStatus;
    private final TextView sendStatus;
    private final TextView title;
    private final EditText draft;
    private final EditText search;
    private final Actions actions;
    private final Runnable backStateChanged;
    private final EdgeLoader sessionLoader;
    private final EdgeLoader messageLoader;
    private ChatViewModel.State rendered;
    private boolean visible;
    private boolean bindingText;
    private int savedSessionId;
    private Anchor savedAnchor;
    private List<ChatMessage> displayedMessages = Collections.emptyList();

    ChatScreen(View root, Actions actions, Runnable backStateChanged, @Nullable Bundle savedState) {
        this.actions = actions;
        this.backStateChanged = backStateChanged;
        if (savedState != null && savedState.containsKey(SAVED_MESSAGE)) {
            savedSessionId = savedState.getInt(SAVED_SESSION);
            savedAnchor = new Anchor(savedState.getInt(SAVED_MESSAGE), savedState.getInt(SAVED_OFFSET));
        }

        drawer = (DrawerLayout) root;
        panel = root.findViewById(R.id.chatHistoryPanel);
        openHistory = root.findViewById(R.id.chatOpenHistory);
        content = root.findViewById(R.id.chatContent);
        accountStatus = root.findViewById(R.id.chatAccountStatus);
        sessionList = root.findViewById(R.id.chatSessions);
        messageList = root.findViewById(R.id.chatMessages);
        create = root.findViewById(R.id.chatCreateSession);
        createInDrawer = root.findViewById(R.id.chatCreateFromHistory);
        send = root.findViewById(R.id.btnSendMessage);
        retrySessions = root.findViewById(R.id.chatMoreSessions);
        retryMessages = root.findViewById(R.id.chatMoreMessages);
        sessionsProgress = root.findViewById(R.id.chatSessionsProgress);
        sessionsStatus = root.findViewById(R.id.chatSessionStatus);
        messagesStatus = root.findViewById(R.id.chatMessageStatus);
        createStatus = root.findViewById(R.id.chatCreateStatus);
        sendStatus = root.findViewById(R.id.chatSendStatus);
        sendRecovery = root.findViewById(R.id.chatSendRecovery);
        reloadHistory = root.findViewById(R.id.chatReloadAfterSend);
        title = root.findViewById(R.id.chatConversationTitle);
        draft = root.findViewById(R.id.etChatMessage);
        search = root.findViewById(R.id.chatSearchHistory);

        LinearLayoutManager sessionLayout = new LinearLayoutManager(root.getContext());
        sessions = new ChatSessionAdapter(this::selectSession);
        sessionList.setLayoutManager(sessionLayout);
        sessionList.setAdapter(sessions);
        sessionList.setItemAnimator(null);

        messageLayout = new LinearLayoutManager(root.getContext());
        messageLayout.setStackFromEnd(true);
        messageList.setLayoutManager(messageLayout);
        messageList.setAdapter(messages);
        messageList.setItemAnimator(null);

        sessionLoader = new EdgeLoader(sessionList, sessionLayout, 1,
                () -> drawer.isDrawerOpen(panel) && search.getText().toString().trim().isEmpty()
                        && rendered.sessions().status() == ChatPageState.Status.SUCCESS
                        && rendered.sessions().hasMore()
                        && sessions.getItemCount() == rendered.sessions().items().size(),
                () -> actions.loadSessions(false));
        messageLoader = new EdgeLoader(messageList, messageLayout, -1,
                () -> !drawer.isDrawerVisible(panel) && rendered.canLoadOlderMessages(),
                () -> actions.loadMessages(rendered.openSessionId(), false));
        configureDrawer();
        configureActions(root);
    }

    private void configureDrawer() {
        drawer.addOnLayoutChangeListener((view, left, top, right, bottom,
                                          oldLeft, oldTop, oldRight, oldBottom) -> {
            float density = view.getResources().getDisplayMetrics().density;
            int width = Math.min(Math.round(320 * density), right - left - Math.round(56 * density));
            if (width > 0 && panel.getLayoutParams().width != width) {
                panel.getLayoutParams().width = width;
                panel.requestLayout();
            }
            backStateChanged.run();
        });
        drawer.addDrawerListener(new DrawerLayout.SimpleDrawerListener() {
            @Override
            public void onDrawerSlide(@NonNull View drawerView, float slideOffset) {
                backStateChanged.run();
            }

            @Override
            public void onDrawerOpened(@NonNull View drawerView) {
                backStateChanged.run();
                sessionLoader.check(false);
            }

            @Override
            public void onDrawerClosed(@NonNull View drawerView) {
                if (search.hasFocus()) {
                    hideKeyboard();
                    search.clearFocus();
                }
                backStateChanged.run();
                messageLoader.check(false);
            }
        });
        openHistory.setOnClickListener(view -> {
            if (rendered != null && rendered.sessionActive()) {
                hideKeyboard();
                drawer.openDrawer(panel);
            }
        });
        drawer.findViewById(R.id.chatCloseHistory).setOnClickListener(view -> closeDrawer());
    }

    private void configureActions(View root) {
        View.OnClickListener createClick = view -> {
            if (view.isEnabled() && rendered != null && rendered.sessionActive()) {
                closeDrawer();
                actions.createSession();
            }
        };
        create.setOnClickListener(createClick);
        createInDrawer.setOnClickListener(createClick);
        retrySessions.setOnClickListener(view -> {
            if (rendered.sessions().status() == ChatPageState.Status.RELOAD_REQUIRED) {
                actions.reloadSessions();
            } else if (rendered.sessions().status() == ChatPageState.Status.ERROR) {
                actions.loadSessions(true);
            }
        });
        retryMessages.setOnClickListener(view -> {
            if (rendered.openSessionId() == null) {
                return;
            }
            if (rendered.messages().status() == ChatPageState.Status.RELOAD_REQUIRED) {
                actions.reloadMessages();
            } else if (rendered.messages().status() == ChatPageState.Status.ERROR) {
                actions.loadMessages(rendered.openSessionId(), true);
            }
        });
        send.setOnClickListener(view -> {
            if (send.isEnabled() && rendered != null && rendered.openSessionId() != null) {
                actions.sendMessage(rendered.openSessionId(), draft.getText().toString());
            }
        });
        reloadHistory.setOnClickListener(view -> {
            if (reloadHistory.isEnabled() && rendered != null && rendered.unconfirmedDraft() != null) {
                actions.reloadUnconfirmedHistory(rendered.openSessionId());
            }
        });
        root.findViewById(R.id.chatDiscardUnconfirmedDraft).setOnClickListener(view -> {
            if (rendered != null && rendered.unconfirmedDraft() != null) {
                actions.discardUnconfirmedDraft(rendered.openSessionId());
            }
        });
        watchText(draft, value -> {
            if (!bindingText && rendered != null && rendered.openSessionId() != null) {
                actions.updateDraft(rendered.openSessionId(), value);
            }
            updateComposer();
        });
        watchText(search, value -> {
            if (!bindingText && rendered != null && rendered.sessionActive()) {
                actions.updateSearchQuery(value);
                sessionList.scrollToPosition(0);
                renderSessions(rendered);
            }
        });
    }

    private void selectSession(int id) {
        if (rendered != null && rendered.sessionActive()
                && rendered.sessions().items().stream().anyMatch(session -> session.getId() == id)) {
            closeDrawer();
            actions.openSession(id);
        }
    }

    void setVisible(boolean visible) {
        this.visible = visible;
        backStateChanged.run();
        if (visible) {
            sessionLoader.check(false);
            messageLoader.check(false);
        }
    }

    boolean handlesBack() {
        return visible && drawer.isDrawerVisible(panel);
    }

    void closeDrawer() {
        if (drawer.isDrawerVisible(panel)) {
            hideKeyboard();
            search.clearFocus();
            drawer.closeDrawer(panel);
        }
    }

    private void hideKeyboard() {
        WindowInsetsControllerCompat controller = ViewCompat.getWindowInsetsController(drawer);
        if (controller != null) {
            controller.hide(WindowInsetsCompat.Type.ime());
        }
    }

    void savePosition(Bundle state) {
        Anchor anchor = captureAnchor();
        if (rendered != null && rendered.openSessionId() != null && anchor != null) {
            state.putInt(SAVED_SESSION, rendered.openSessionId());
            state.putInt(SAVED_MESSAGE, anchor.messageId());
            state.putInt(SAVED_OFFSET, anchor.offset());
        }
    }

    void render(ChatViewModel.State state) {
        ChatViewModel.State previous = rendered;
        rendered = state;
        boolean active = state.sessionActive();
        boolean changedSession = previous == null
                || !Objects.equals(previous.openSessionId(), state.openSessionId());
        boolean opened = active && state.openSessionId() != null;
        boolean unconfirmed = opened && state.unconfirmedDraft() != null;
        boolean sent = previous != null && previous.sendAction() != state.sendAction()
                && state.sendAction().getStatus() == Resource.Status.SUCCESS;
        boolean reset = previous != null && state.sessions().status() == ChatPageState.Status.IDLE
                && previous.sessions().status() != ChatPageState.Status.IDLE;
        if (!active || reset) {
            closeDrawer();
            sessions.submitList(null);
            sessionList.scrollToPosition(0);
        }
        drawer.setDrawerLockMode(active ? DrawerLayout.LOCK_MODE_UNLOCKED
                : DrawerLayout.LOCK_MODE_LOCKED_CLOSED, panel);
        content.setVisibility(active ? View.VISIBLE : View.GONE);
        accountStatus.setVisibility(active ? View.GONE : View.VISIBLE);
        openHistory.setEnabled(active);

        bindingText = true;
        try {
            setEditor(search, active ? actions.searchQuery() : "");
            setEditor(draft, !opened ? "" : unconfirmed ? state.unconfirmedDraft()
                    : actions.draftFor(state.openSessionId()));
        } finally {
            bindingText = false;
        }

        if (previous == null || changedSession || reset || previous.sessions() != state.sessions()) {
            renderSessions(state);
        }
        CharSequence conversationTitle = title.getContext().getText(R.string.chat_title);
        if (opened) {
            for (ChatSession session : state.sessions().items()) {
                if (session.getId() == state.openSessionId()) {
                    conversationTitle = session.getTitle();
                    break;
                }
            }
        }
        if (!TextUtils.equals(title.getText(), conversationTitle)) {
            title.setText(conversationTitle);
        }

        boolean canCreate = active && state.createAction().getStatus() != Resource.Status.LOADING;
        create.setEnabled(canCreate);
        createInDrawer.setEnabled(canCreate);
        renderAction(createStatus, state.createAction(), R.string.chat_creating);
        if (unconfirmed) {
            setStatus(sendStatus, sendStatus.getContext().getText(R.string.chat_send_unconfirmed));
        } else {
            renderAction(sendStatus, state.sendAction(), R.string.chat_sending);
        }
        sendRecovery.setVisibility(unconfirmed ? View.VISIBLE : View.GONE);
        reloadHistory.setEnabled(unconfirmed && state.messages().status() != ChatPageState.Status.LOADING);
        CharSequence previousMessageStatus = messagesStatus.getText();
        int previousRetryVisibility = retryMessages.getVisibility();
        if (opened) {
            int empty = state.visibleMessages().isEmpty() ? R.string.chat_no_messages : 0;
            renderPage(state.messages(), messagesStatus, retryMessages, R.string.chat_loading_messages,
                    empty, R.string.chat_messages_reload_required, R.string.chat_reload_after_send);
        } else {
            setStatus(messagesStatus, messagesStatus.getContext().getText(R.string.chat_choose_session));
            retryMessages.setVisibility(View.GONE);
        }
        boolean controlsChanged = !TextUtils.equals(previousMessageStatus, messagesStatus.getText())
                || previousRetryVisibility != retryMessages.getVisibility();
        renderMessages(opened ? state.visibleMessages() : Collections.emptyList(),
                changedSession, sent, controlsChanged);
        updateComposer();
    }

    private void renderSessions(ChatViewModel.State state) {
        List<ChatSessionAdapter.Item> rows = new ArrayList<>();
        String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        if (state.sessionActive()) {
            for (ChatSession session : state.sessions().items()) {
                if (session.getTitle().toLowerCase(Locale.ROOT).contains(query)) {
                    rows.add(new ChatSessionAdapter.Item(session.getId(), session.getTitle(),
                            Objects.equals(session.getId(), state.openSessionId())));
                }
            }
        }
        sessions.submitList(rows.isEmpty() ? null : rows, () -> sessionLoader.check(false));
        int empty = query.isEmpty() ? R.string.chat_no_sessions : R.string.chat_search_empty;
        renderPage(state.sessions(), sessionsStatus, retrySessions, R.string.chat_loading_sessions,
                empty, R.string.chat_sessions_reload_required, R.string.chat_reload_sessions);
        boolean loading = state.sessions().status() == ChatPageState.Status.LOADING;
        sessionsProgress.setVisibility(loading ? View.VISIBLE : View.GONE);
        if (state.sessions().status() == ChatPageState.Status.SUCCESS && rows.isEmpty()) {
            setStatus(sessionsStatus, sessionsStatus.getContext().getText(empty));
        }
    }

    private void renderMessages(List<ChatMessage> next, boolean changedSession, boolean sent,
                                boolean controlsChanged) {
        boolean empty = displayedMessages.isEmpty();
        if (!changedSession && !controlsChanged && displayedMessages.equals(next)) {
            return;
        }
        boolean atEnd = !messageList.canScrollVertically(1);
        Anchor anchor = changedSession ? null : captureAnchor();
        if (savedAnchor != null && !next.isEmpty()) {
            if (Objects.equals(rendered.openSessionId(), savedSessionId)) {
                anchor = savedAnchor;
            }
            savedAnchor = null;
        }
        displayedMessages = next;
        messages.replace(next);
        if (changedSession) {
            messageList.stopScroll();
        }
        if (!next.isEmpty() && !(sent && atEnd) && anchor != null) {
            for (int position = 0; position < next.size(); position++) {
                if (next.get(position).getId() == anchor.messageId()) {
                    messageLayout.scrollToPositionWithOffset(position, anchor.offset());
                    messageLoader.check(false);
                    return;
                }
            }
        }
        if (!next.isEmpty() && (changedSession || empty || anchor != null || (sent && atEnd))) {
            messageLayout.scrollToPosition(next.size() - 1);
        }
        messageLoader.check(false);
    }

    private Anchor captureAnchor() {
        int position = messageLayout.findFirstVisibleItemPosition();
        View row = messageLayout.findViewByPosition(position);
        if (row == null) {
            return null;
        }
        ChatMessageAdapter.Row holder = (ChatMessageAdapter.Row) messageList.getChildViewHolder(row);
        return new Anchor(holder.messageId,
                messageLayout.getDecoratedTop(row) - messageList.getPaddingTop());
    }

    private void updateComposer() {
        boolean ready = rendered != null && rendered.sessionActive()
                && rendered.openSessionId() != null && !rendered.sendInFlight()
                && rendered.unconfirmedDraft() == null;
        draft.setEnabled(ready);
        send.setEnabled(ready && draft.getText().length() > 0);
    }

    private static void setEditor(EditText editor, String value) {
        if (!value.contentEquals(editor.getText())) {
            editor.setText(value);
            editor.setSelection(editor.length());
        }
    }

    private static void watchText(EditText editor, Consumer<String> action) {
        editor.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence text, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence text, int start, int before, int count) {
                action.accept(text.toString());
            }

            @Override
            public void afterTextChanged(Editable text) {}
        });
    }

    private static void renderPage(ChatPageState<?> page, TextView status, MaterialButton retry,
                                   @StringRes int loading, @StringRes int empty,
                                   @StringRes int mismatch, @StringRes int reloadAction) {
        CharSequence text = switch (page.status()) {
            case LOADING -> page.items().isEmpty() ? status.getContext().getText(loading) : null;
            case EMPTY -> empty == 0 ? null : status.getContext().getText(empty);
            case ERROR -> page.error();
            case RELOAD_REQUIRED -> status.getContext().getText(mismatch);
            default -> null;
        };
        setStatus(status, text);
        boolean reload = page.status() == ChatPageState.Status.RELOAD_REQUIRED;
        retry.setText(reload ? reloadAction : R.string.chat_retry);
        retry.setVisibility(reload || page.status() == ChatPageState.Status.ERROR ? View.VISIBLE : View.GONE);
    }

    private static void renderAction(TextView status, Resource<?> result, @StringRes int loading) {
        CharSequence text = switch (result.getStatus()) {
            case LOADING -> status.getContext().getText(loading);
            case ERROR -> result.getMessage();
            default -> null;
        };
        setStatus(status, text);
    }

    private static void setStatus(TextView view, CharSequence message) {
        if (!TextUtils.equals(view.getText(), message == null ? "" : message)) {
            view.setText(message);
        }
        view.setVisibility(message == null ? View.GONE : View.VISIBLE);
    }

    private final class EdgeLoader {
        private final RecyclerView list;
        private final LinearLayoutManager layout;
        private final int direction;
        private final BooleanSupplier eligible;
        private final Runnable load;
        private boolean posted;
        private boolean approachingEdge;

        EdgeLoader(RecyclerView list, LinearLayoutManager layout, int direction,
                   BooleanSupplier eligible, Runnable load) {
            this.list = list;
            this.layout = layout;
            this.direction = direction;
            this.eligible = eligible;
            this.load = load;
            list.addOnScrollListener(new RecyclerView.OnScrollListener() {
                @Override
                public void onScrolled(@NonNull RecyclerView recycler, int dx, int dy) {
                    if (Integer.signum(dy) == direction) {
                        check(true);
                    }
                }
            });
            list.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) -> check(false));
        }

        void check(boolean fromScroll) {
            approachingEdge |= fromScroll;
            if (!posted) {
                posted = true;
                list.post(this::loadIfNeeded);
            }
        }

        private void loadIfNeeded() {
            posted = false;
            boolean moved = approachingEdge;
            approachingEdge = false;
            if (!visible || rendered == null || !rendered.sessionActive() || !list.isShown()
                    || list.isLayoutRequested() || !eligible.getAsBoolean()) {
                return;
            }
            int first = layout.findFirstVisibleItemPosition();
            int last = layout.findLastVisibleItemPosition();
            int count = layout.getItemCount();
            if (first == RecyclerView.NO_POSITION || last == RecyclerView.NO_POSITION || count == 0) {
                return;
            }
            boolean underfilled = !list.canScrollVertically(-1) && !list.canScrollVertically(1);
            boolean nearEdge = direction > 0 ? last >= count - PREFETCH_ROWS : first < PREFETCH_ROWS;
            if (underfilled || (moved && nearEdge)) {
                load.run();
            }
        }
    }
}
