package com.example.expensetracker.presentation.ui.fragment.chatbot;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.example.expensetracker.R;
import com.example.expensetracker.domain.common.Resource;
import com.example.expensetracker.domain.model.ChatMessage;
import com.example.expensetracker.domain.model.ChatSession;
import com.example.expensetracker.presentation.viewmodel.ChatPageState;
import com.example.expensetracker.presentation.viewmodel.ChatViewModel;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

@RunWith(AndroidJUnit4.class)
public class ChatScreenTest {
    private static final ChatSession FIRST = new ChatSession(7, "First", null, null, null);
    private static final ChatSession SECOND = new ChatSession(3, "Second", null, null, null);

    @Test
    public void renderingAndSessionActionsFollowViewModelState() {
        onMain(() -> {
            Fixture fixture = new Fixture();
            fixture.render(true, null, empty(ChatPageState.Status.LOADING), empty(ChatPageState.Status.IDLE),
                    idle(), idle(), false);
            assertEquals(fixture.string(R.string.chat_loading_sessions), fixture.text(R.id.chatSessionStatus));
            fixture.render(true, null, empty(ChatPageState.Status.EMPTY), empty(ChatPageState.Status.IDLE),
                    idle(), idle(), false);
            assertEquals(fixture.string(R.string.chat_no_sessions), fixture.text(R.id.chatSessionStatus));
            fixture.view(R.id.chatCreateSession).performClick();
            assertEquals(1, fixture.creates);
            fixture.render(true, null, sessionPage(), empty(ChatPageState.Status.IDLE),
                    Resource.loading(), idle(), false);
            fixture.view(R.id.chatCreateSession).performClick();
            assertEquals(1, fixture.creates);
            assertEquals(fixture.string(R.string.chat_creating), fixture.text(R.id.chatCreateStatus));
            RecyclerView sessions = fixture.view(R.id.chatSessions);
            ChatSessionAdapter adapter = (ChatSessionAdapter) sessions.getAdapter();
            assertEquals("First", adapter.getCurrentList().get(0).title());
            assertEquals("Second", adapter.getCurrentList().get(1).title());
        });
    }

    @Test
    public void composerBlocksPendingSendRetainsFailedDraftAndClearsOnSuccess() {
        onMain(() -> {
            Fixture fixture = new Fixture();
            fixture.render(true, 7, sessionPage(), empty(ChatPageState.Status.EMPTY), idle(), idle(), false);
            assertEquals(fixture.string(R.string.chat_no_messages), fixture.text(R.id.chatMessageStatus));
            fixture.draft().setText("Message");
            fixture.view(R.id.btnSendMessage).performClick();
            assertEquals("Message", fixture.sent);
            assertEquals(Integer.valueOf(7), fixture.sentSession);

            fixture.render(true, 7, sessionPage(), empty(ChatPageState.Status.EMPTY),
                    idle(), Resource.loading(), true);
            assertFalse(fixture.view(R.id.btnSendMessage).isEnabled());
            fixture.view(R.id.btnSendMessage).performClick();
            assertEquals(1, fixture.sends);

            fixture.render(true, 7, sessionPage(), empty(ChatPageState.Status.EMPTY),
                    idle(), Resource.error("Send failed"), false);
            assertEquals("Message", fixture.draft().getText().toString());
            assertEquals("Send failed", fixture.text(R.id.chatSendStatus));
            ChatMessage confirmed = message(4, 7, "Message");
            fixture.render(true, 7, sessionPage(), page(ChatPageState.Status.SUCCESS, null, confirmed),
                    idle(), Resource.success(confirmed), false);
            assertEquals("", fixture.draft().getText().toString());
            assertEquals(1, fixture.messageCount());
        });
    }

    @Test
    public void paginationAndLoadErrorsKeepOrderedRowsAndRetryCorrectAction() {
        onMain(() -> {
            Fixture fixture = new Fixture();
            ChatMessage first = message(9, 7, "First message");
            ChatMessage second = message(2, 7, "Second message");
            fixture.render(true, 7, sessionPage(), page(ChatPageState.Status.SUCCESS, null, first, second),
                    idle(), idle(), false);
            assertEquals(View.GONE, fixture.view(R.id.chatMoreSessions).getVisibility());
            assertEquals(View.GONE, fixture.view(R.id.chatMoreMessages).getVisibility());
            assertEquals("First message", fixture.rowText(0));
            assertEquals("Second message", fixture.rowText(1));

            fixture.render(true, 7, page(ChatPageState.Status.ERROR, "Session error", FIRST, SECOND),
                    page(ChatPageState.Status.ERROR, "Message error", first, second), idle(), idle(), false);
            assertEquals("Session error", fixture.text(R.id.chatSessionStatus));
            assertEquals("Message error", fixture.text(R.id.chatMessageStatus));
            fixture.view(R.id.chatMoreSessions).performClick();
            fixture.view(R.id.chatMoreMessages).performClick();
            assertEquals(Boolean.TRUE, fixture.retrySessions);
            assertEquals(Boolean.TRUE, fixture.retryMessages);
            assertEquals(2, fixture.messageCount());

            fixture.render(true, 7, page(ChatPageState.Status.RELOAD_REQUIRED, null, FIRST, SECOND),
                    page(ChatPageState.Status.SUCCESS, null, first, second), idle(), idle(), false);
            assertEquals(fixture.string(R.string.chat_reload_sessions), fixture.text(R.id.chatMoreSessions));
            assertEquals(fixture.string(R.string.chat_sessions_reload_required), fixture.text(R.id.chatSessionStatus));
            fixture.view(R.id.chatMoreSessions).performClick();
            assertEquals(1, fixture.sessionReloads);
        });
    }

    @Test
    public void changingSelectionAndAccountClearsPrivateViewsAndRebindingUsesCurrentSnapshot() {
        onMain(() -> {
            Fixture original = new Fixture();
            original.render(true, 7, sessionPage(), page(ChatPageState.Status.SUCCESS, null, message(9, 7, "Old")),
                    idle(), idle(), false);
            original.draft().setText("Private draft");
            original.render(true, 3, sessionPage(), empty(ChatPageState.Status.LOADING), idle(), idle(), true);
            assertEquals(0, original.messageCount());
            assertEquals("", original.draft().getText().toString());
            assertFalse(original.view(R.id.btnSendMessage).isEnabled());

            ChatPageState<ChatMessage> second = page(ChatPageState.Status.SUCCESS, null, message(2, 3, "Current"));
            original.render(true, 3, sessionPage(), second, idle(), idle(), true);
            Fixture rebound = new Fixture();
            rebound.render(true, 3, sessionPage(), second, idle(), idle(), true);
            assertEquals("Current", rebound.rowText(0));
            assertEquals("", rebound.draft().getText().toString());
            assertFalse(rebound.view(R.id.btnSendMessage).isEnabled());

            rebound.render(false, null, empty(ChatPageState.Status.IDLE), empty(ChatPageState.Status.IDLE),
                    idle(), idle(), false);
            assertEquals(View.GONE, rebound.view(R.id.chatContent).getVisibility());
            assertEquals(0, rebound.messageCount());
            assertEquals(0, rebound.<RecyclerView>view(R.id.chatSessions).getAdapter().getItemCount());

            rebound.render(true, null, empty(ChatPageState.Status.LOADING), empty(ChatPageState.Status.IDLE),
                    idle(), idle(), false);
            assertTrue(rebound.view(R.id.chatCreateSession).isEnabled());
            assertEquals(0, rebound.messageCount());
            rebound.view(R.id.btnSendMessage).performClick();
            assertNull(rebound.sent);
        });
    }

    private static void onMain(Runnable test) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(test);
    }

    private static <T> Resource<T> idle() {
        return Resource.idle();
    }

    private static ChatMessage message(int id, int session, String content) {
        return new ChatMessage(id, session, ChatMessage.ROLE_USER, content, null);
    }

    private static ChatPageState<ChatSession> sessionPage() {
        return page(ChatPageState.Status.SUCCESS, null, FIRST, SECOND);
    }

    private static <T> ChatPageState<T> empty(ChatPageState.Status status) {
        return new ChatPageState<>(status, Collections.emptyList(), 0, 0, 0, 0, null);
    }

    @SafeVarargs
    private static <T> ChatPageState<T> page(ChatPageState.Status status, String error, T... items) {
        return new ChatPageState<>(status, Arrays.asList(items), 1, 2, 4, 2, error);
    }

    private static final class Fixture implements ChatScreen.Actions {
        private final View root;
        private final ChatScreen screen;
        private int creates;
        private String sent;
        private Integer sentSession;
        private int sends;
        private Boolean retrySessions;
        private int sessionReloads;
        private Boolean retryMessages;
        private final Map<Integer, String> drafts = new HashMap<>();
        private String query = "";

        Fixture() {
            ContextThemeWrapper context = new ContextThemeWrapper(
                    InstrumentationRegistry.getInstrumentation().getTargetContext(), R.style.Theme_ExpenseTracker);
            root = LayoutInflater.from(context).inflate(R.layout.fragment_chatbot, null);
            screen = new ChatScreen(root, this, () -> {}, null);
        }

        void render(boolean active, Integer selected, ChatPageState<ChatSession> sessions,
                    ChatPageState<ChatMessage> messages, Resource<ChatSession> create,
                    Resource<ChatMessage> send, boolean pending) {
            if (selected != null && send.getStatus() == Resource.Status.SUCCESS) {
                drafts.remove(selected);
            }
            screen.render(new ChatViewModel.State(active, sessions, selected, messages,
                    messages.items(), create, send, null, pending));
        }

        <T extends View> T view(int id) {
            return root.findViewById(id);
        }

        String string(int id) {
            return root.getResources().getString(id);
        }

        String text(int id) {
            return this.<TextView>view(id).getText().toString();
        }

        EditText draft() {
            return view(R.id.etChatMessage);
        }

        int messageCount() {
            return this.<RecyclerView>view(R.id.chatMessages).getAdapter().getItemCount();
        }

        String rowText(int position) {
            RecyclerView list = view(R.id.chatMessages);
            ChatMessageAdapter adapter = (ChatMessageAdapter) list.getAdapter();
            ChatMessageAdapter.Row row = adapter.onCreateViewHolder(list, 0);
            adapter.onBindViewHolder(row, position);
            return ((TextView) row.itemView.findViewById(R.id.chatMessageContent)).getText().toString();
        }

        @Override
        public void createSession() {
            creates++;
        }

        @Override
        public void openSession(int sessionId) {
        }

        @Override
        public void loadSessions(boolean retry) {
            retrySessions = retry;
        }

        @Override
        public void reloadSessions() {
            sessionReloads++;
        }

        @Override
        public void loadMessages(int sessionId, boolean retry) {
            retryMessages = retry;
        }

        @Override
        public void reloadMessages() {
        }

        @Override
        public void sendMessage(int sessionId, String content) {
            sentSession = sessionId;
            sent = content;
            sends++;
        }

        @Override
        public void reloadUnconfirmedHistory(int sessionId) {
        }

        @Override
        public void discardUnconfirmedDraft(int sessionId) {
        }

        @Override
        public String draftFor(int sessionId) {
            return drafts.getOrDefault(sessionId, "");
        }

        @Override
        public void updateDraft(int sessionId, String text) {
            drafts.put(sessionId, text);
        }

        @Override
        public String searchQuery() {
            return query;
        }

        @Override
        public void updateSearchQuery(String query) {
            this.query = query;
        }
    }
}
