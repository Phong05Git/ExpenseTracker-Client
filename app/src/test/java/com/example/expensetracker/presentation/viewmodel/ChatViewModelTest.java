package com.example.expensetracker.presentation.viewmodel;

import static com.example.expensetracker.presentation.viewmodel.ChatPageState.Status.EMPTY;
import static com.example.expensetracker.presentation.viewmodel.ChatPageState.Status.ERROR;
import static com.example.expensetracker.presentation.viewmodel.ChatPageState.Status.IDLE;
import static com.example.expensetracker.presentation.viewmodel.ChatPageState.Status.LOADING;
import static com.example.expensetracker.presentation.viewmodel.ChatPageState.Status.SUCCESS;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import androidx.arch.core.executor.ArchTaskExecutor;
import androidx.arch.core.executor.TaskExecutor;
import androidx.lifecycle.Observer;

import com.example.expensetracker.data.session.SessionManager;
import com.example.expensetracker.domain.common.Resource;
import com.example.expensetracker.domain.model.ChatMessage;
import com.example.expensetracker.domain.model.ChatSession;
import com.example.expensetracker.domain.model.PagedResult;
import com.example.expensetracker.domain.repository.ChatRepository;
import com.example.expensetracker.domain.usecase.chat.CreateChatSessionUseCase;
import com.example.expensetracker.domain.usecase.chat.GetChatMessagesUseCase;
import com.example.expensetracker.domain.usecase.chat.GetChatSessionsUseCase;
import com.example.expensetracker.domain.usecase.chat.SendChatMessageUseCase;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.TestScheduler;
import io.reactivex.rxjava3.subjects.SingleSubject;

public class ChatViewModelTest {
    private final SessionManager sessionManager = new SessionManager();
    private final FakeRepository repository = new FakeRepository();
    private final TestScheduler io = new TestScheduler();
    private final TestScheduler main = new TestScheduler();
    private ChatViewModel viewModel;

    @Before
    public void setUp() {
        ArchTaskExecutor.getInstance().setDelegate(new TaskExecutor() {
            @Override
            public void executeOnDiskIO(Runnable task) {
                task.run();
            }

            @Override
            public void postToMainThread(Runnable task) {
                task.run();
            }

            @Override
            public boolean isMainThread() {
                return true;
            }
        });
        sessionManager.reset();
        viewModel = new ChatViewModel(new GetChatSessionsUseCase(repository),
                new CreateChatSessionUseCase(repository), new GetChatMessagesUseCase(repository),
                new SendChatMessageUseCase(repository), sessionManager, io, main);
        main.triggerActions();
    }

    @After
    public void tearDown() {
        viewModel.onCleared();
        ArchTaskExecutor.getInstance().setDelegate(null);
    }

    @Test
    public void sessionsTransitionThroughLoadingEmptyErrorAndSuccess() {
        assertEquals(IDLE, state().sessions().status());
        viewModel.refreshSessions();
        assertEquals(LOADING, state().sessions().status());
        last(repository.sessions).onSuccess(page(1, 20, 0, 0));
        main.triggerActions();
        assertEquals(EMPTY, state().sessions().status());
        viewModel.loadNextSessions();
        io.triggerActions();
        assertEquals(1, repository.sessions.size());

        viewModel.refreshSessions();
        last(repository.sessions).onSuccess(Resource.error("Session list failed"));
        main.triggerActions();
        assertEquals(ERROR, state().sessions().status());
        assertEquals("Session list failed", state().sessions().error());

        viewModel.refreshSessions();
        last(repository.sessions).onSuccess(page(1, 20, 1, 1, session(8)));
        main.triggerActions();
        assertEquals(SUCCESS, state().sessions().status());
        assertEquals(8, state().sessions().items().get(0).getId());
    }

    @Test
    public void sessionsAppendInServerOrderAndRetryFailedPageWithoutLosingItems() {
        viewModel.loadNextSessions();
        viewModel.loadNextSessions();
        last(repository.sessions).onSuccess(page(1, 20, 21, 2, session(9), session(3)));
        main.triggerActions();

        viewModel.loadNextSessions();
        last(repository.sessions).onError(new IllegalStateException());
        main.triggerActions();
        assertEquals(ERROR, state().sessions().status());
        assertEquals(1, state().sessions().page());
        assertEquals(2, state().sessions().items().size());

        viewModel.retrySessions();
        last(repository.sessions).onSuccess(page(2, 20, 21, 2, session(3), session(7)));
        main.triggerActions();
        assertEquals(Arrays.asList(1, 2, 2), repository.sessionPages);
        assertEquals(Arrays.asList(9, 3, 7),
                state().sessions().items().stream().map(ChatSession::getId).toList());
        assertEquals(20, state().sessions().pageSize());
        assertEquals(21, state().sessions().totalItems());
        assertEquals(2, state().sessions().totalPages());
        assertFalse(state().sessions().hasMore());
        viewModel.loadNextSessions();
        io.triggerActions();
        assertEquals(3, repository.sessions.size());
    }

    @Test
    public void retryRefreshAfterCreateRequestsPageOneEvenWhenMorePagesWereLoaded() {
        viewModel.loadNextSessions();
        last(repository.sessions).onSuccess(page(1, 20, 41, 3, session(9)));
        main.triggerActions();
        viewModel.loadNextSessions();
        last(repository.sessions).onSuccess(page(2, 20, 41, 3, session(3)));
        main.triggerActions();

        viewModel.createSession(null);
        last(repository.creates).onSuccess(Resource.success(session(12)));
        main.triggerActions();
        last(repository.sessions).onSuccess(Resource.error("Refresh failed"));
        main.triggerActions();
        assertEquals(2, state().sessions().page());
        assertEquals(ERROR, state().sessions().status());

        viewModel.retrySessions();
        last(repository.sessions).onSuccess(page(1, 20, 42, 3, session(12)));
        main.triggerActions();
        assertEquals(Arrays.asList(1, 2, 1, 1), repository.sessionPages);
        assertEquals(12, state().sessions().items().get(0).getId());
    }

    @Test
    public void createSessionPreventsDuplicateAndOpensServerSessionThenRefreshes() {
        viewModel.createSession("Example");
        viewModel.createSession("Example");
        assertEquals(Resource.Status.LOADING, state().createAction().getStatus());
        ChatSession created = session(15);
        last(repository.creates).onSuccess(Resource.success(created));
        main.triggerActions();
        io.triggerActions();

        assertEquals(1, repository.creates.size());
        assertSame(created, state().createAction().getData());
        assertEquals(Integer.valueOf(15), state().openSessionId());
        assertEquals(Collections.singletonList(15), repository.messageSessions);
        assertEquals(Collections.singletonList(1), repository.sessionPages);
    }

    @Test
    public void createResultDoesNotOverrideNewerSelectionAndErrorsRemainRetryable() {
        viewModel.createSession("Example");
        last(repository.creates).onSuccess(Resource.error("Create failed"));
        main.triggerActions();
        assertEquals("Create failed", state().createAction().getMessage());
        assertNull(state().openSessionId());

        viewModel.createSession("Example");
        viewModel.openSession(7);
        last(repository.creates).onSuccess(Resource.success(session(15)));
        main.triggerActions();
        assertEquals(Integer.valueOf(7), state().openSessionId());
    }

    @Test
    public void switchingSessionsCancelsReadsAndDiscardsQueuedResultEvenWhenReopening() {
        viewModel.openSession(4);
        SingleSubject<Resource<PagedResult<ChatMessage>>> first = last(repository.messages);
        first.onSuccess(page(1, 30, 1, 1, message(11, 4)));
        viewModel.openSession(8);
        SingleSubject<Resource<PagedResult<ChatMessage>>> second = last(repository.messages);
        assertTrue(second.hasObservers());

        viewModel.openSession(4);
        assertFalse(second.hasObservers());
        assertTrue(state().visibleMessages().isEmpty());
        second.onSuccess(page(1, 30, 1, 1, message(22, 8)));
        main.triggerActions();
        assertEquals(LOADING, state().messages().status());
        last(repository.messages).onSuccess(page(1, 30, 1, 1, message(33, 4)));
        main.triggerActions();

        assertEquals(Arrays.asList(4, 8, 4), repository.messageSessions);
        assertEquals(Collections.singletonList(33), visibleIds());
    }

    @Test
    public void messagePageErrorCanRetryAndReturnEmpty() {
        viewModel.openSession(4);
        assertEquals(LOADING, state().messages().status());
        last(repository.messages).onSuccess(Resource.error("Message list failed"));
        main.triggerActions();
        assertEquals(ERROR, state().messages().status());
        assertEquals("Message list failed", state().messages().error());

        viewModel.retryMessages();
        last(repository.messages).onSuccess(page(1, 30, 0, 0));
        main.triggerActions();
        assertEquals(EMPTY, state().messages().status());
        assertTrue(state().visibleMessages().isEmpty());
        assertEquals(Arrays.asList(1, 1), repository.messagePages);
    }

    @Test
    public void sentMessageIsShownOnceAsServerPagesArriveAndRepeatedTapDoesNotPost() {
        viewModel.openSession(4);
        last(repository.messages).onSuccess(page(1, 30, 31, 2, message(9, 4)));
        main.triggerActions();
        viewModel.sendMessage("Test");
        viewModel.sendMessage("Test");
        assertTrue(state().sendInFlight());
        ChatMessage sent = message(7, 4);
        last(repository.sends).onSuccess(Resource.success(sent));
        main.triggerActions();
        assertSame(sent, state().sendAction().getData());
        assertEquals(Arrays.asList(9, 7), visibleIds());
        assertEquals(1, repository.sends.size());

        viewModel.loadNextMessages();
        last(repository.messages).onSuccess(page(2, 30, 31, 2, message(2, 4), message(7, 4)));
        main.triggerActions();
        assertEquals(Arrays.asList(1, 2), repository.messagePages);
        assertEquals(Arrays.asList(9, 2, 7), visibleIds());
        assertEquals(2, state().messages().page());
        assertEquals(31, state().messages().totalItems());
        assertFalse(state().sendInFlight());
    }

    @Test
    public void sendStaysGuardedAcrossSelectionAndFailureAllowsRetryWithoutCreatingMessage() {
        viewModel.openSession(4);
        viewModel.sendMessage("Test");
        SingleSubject<Resource<ChatMessage>> oldWrite = last(repository.sends);
        viewModel.openSession(8);
        viewModel.openSession(4);
        viewModel.sendMessage("Test");
        io.triggerActions();
        assertTrue(oldWrite.hasObservers());
        assertEquals(1, repository.sends.size());
        oldWrite.onSuccess(Resource.success(message(5, 4)));
        main.triggerActions();
        assertEquals(Resource.Status.IDLE, state().sendAction().getStatus());
        assertTrue(state().visibleMessages().isEmpty());

        viewModel.sendMessage("Another");
        last(repository.sends).onSuccess(Resource.error("Send failed"));
        main.triggerActions();
        assertEquals("Send failed", state().sendAction().getMessage());
        assertTrue(state().visibleMessages().isEmpty());
        viewModel.sendMessage("Another");
        io.triggerActions();
        assertEquals(3, repository.sends.size());
    }

    @Test
    public void logoutAndImmediateLoginClearAllStateBeforeQueuedCompletionsCanPublish() {
        viewModel.refreshSessions();
        last(repository.sessions).onSuccess(page(1, 20, 1, 1, session(4)));
        main.triggerActions();
        viewModel.openSession(4);
        last(repository.messages).onSuccess(page(1, 30, 1, 1, message(6, 4)));
        main.triggerActions();

        viewModel.refreshMessages();
        SingleSubject<Resource<PagedResult<ChatMessage>>> oldRead = last(repository.messages);
        viewModel.sendMessage("Test");
        SingleSubject<Resource<ChatMessage>> oldWrite = last(repository.sends);
        viewModel.createSession("Test");
        last(repository.creates).onSuccess(Resource.success(session(21)));

        List<ChatViewModel.State> changes = new ArrayList<>();
        Observer<ChatViewModel.State> observer = changes::add;
        viewModel.getState().observeForever(observer);
        try {
            changes.clear();
            sessionManager.invalidateSession();
            sessionManager.reset();
            main.triggerActions();

            assertFalse(oldRead.hasObservers());
            assertFalse(oldWrite.hasObservers());
            assertTrue(state().sessionActive());
            assertNull(state().openSessionId());
            assertEquals(IDLE, state().sessions().status());
            assertEquals(IDLE, state().messages().status());
            assertEquals(Resource.Status.IDLE, state().createAction().getStatus());
            assertEquals(Resource.Status.IDLE, state().sendAction().getStatus());

            oldRead.onSuccess(page(1, 30, 1, 1, message(8, 4)));
            oldWrite.onSuccess(Resource.success(message(9, 4)));
            viewModel.refreshSessions();
            last(repository.sessions).onSuccess(page(1, 20, 1, 1, session(99)));
            main.triggerActions();

            for (ChatViewModel.State snapshot : changes) {
                assertNull(snapshot.openSessionId());
                assertTrue(snapshot.visibleMessages().isEmpty());
                assertTrue(snapshot.sessions().items().stream().allMatch(session -> session.getId() == 99));
            }
            assertEquals(99, state().sessions().items().get(0).getId());
        } finally {
            viewModel.getState().removeObserver(observer);
        }
    }

    @Test
    public void replacementAloneResetsStateAndLogoutRejectsOperations() {
        viewModel.openSession(4);
        last(repository.messages).onSuccess(page(1, 30, 1, 1, message(6, 4)));
        main.triggerActions();
        sessionManager.reset();
        assertNull(state().openSessionId());
        main.triggerActions();
        assertNull(state().openSessionId());
        assertTrue(state().visibleMessages().isEmpty());

        viewModel.openSession(8);
        sessionManager.notifySessionExpired();
        io.triggerActions();
        main.triggerActions();
        viewModel.refreshSessions();
        viewModel.createSession("Test");
        viewModel.openSession(4);
        viewModel.sendMessage("Test");
        io.triggerActions();
        assertFalse(state().sessionActive());
        assertEquals(1, repository.messages.size());
        assertTrue(repository.sessions.isEmpty());
        assertTrue(repository.creates.isEmpty());
        assertTrue(repository.sends.isEmpty());
    }

    @Test
    public void clearingDisposesPendingRequestsAndPreventsFurtherActions() {
        viewModel.openSession(4);
        SingleSubject<Resource<PagedResult<ChatMessage>>> read = last(repository.messages);
        viewModel.sendMessage("Test");
        SingleSubject<Resource<ChatMessage>> write = last(repository.sends);

        viewModel.onCleared();
        assertFalse(read.hasObservers());
        assertFalse(write.hasObservers());
        sessionManager.reset();
        main.triggerActions();
        viewModel.openSession(8);
        io.triggerActions();
        assertFalse(state().sessionActive());
        assertTrue(state().visibleMessages().isEmpty());
        assertEquals(1, repository.messages.size());
    }

    private ChatViewModel.State state() {
        return viewModel.getState().getValue();
    }

    private List<Integer> visibleIds() {
        return state().visibleMessages().stream().map(ChatMessage::getId).toList();
    }

    private <T> T last(List<T> list) {
        io.triggerActions();
        return list.get(list.size() - 1);
    }

    @SafeVarargs
    private static <T> Resource<PagedResult<T>> page(
            int page, int size, int totalItems, int totalPages, T... items) {
        return Resource.success(new PagedResult<>(Arrays.asList(items), page, size, totalItems, totalPages));
    }

    private static ChatSession session(int id) {
        return new ChatSession(id, "Example", null, null, null);
    }

    private static ChatMessage message(int id, int sessionId) {
        return new ChatMessage(id, sessionId, ChatMessage.ROLE_USER, "Example", null);
    }

    private static final class FakeRepository implements ChatRepository {
        private final List<Integer> sessionPages = new ArrayList<>();
        private final List<Integer> messagePages = new ArrayList<>();
        private final List<Integer> messageSessions = new ArrayList<>();
        private final List<SingleSubject<Resource<PagedResult<ChatSession>>>> sessions = new ArrayList<>();
        private final List<SingleSubject<Resource<PagedResult<ChatMessage>>>> messages = new ArrayList<>();
        private final List<SingleSubject<Resource<ChatSession>>> creates = new ArrayList<>();
        private final List<SingleSubject<Resource<ChatMessage>>> sends = new ArrayList<>();

        @Override
        public Single<Resource<PagedResult<ChatSession>>> getSessions(int page, int pageSize) {
            sessionPages.add(page);
            return enqueue(sessions);
        }

        @Override
        public Single<Resource<ChatSession>> createSession(String title) {
            return enqueue(creates);
        }

        @Override
        public Single<Resource<PagedResult<ChatMessage>>> getMessages(int sessionId, int page, int pageSize) {
            messageSessions.add(sessionId);
            messagePages.add(page);
            return enqueue(messages);
        }

        @Override
        public Single<Resource<ChatMessage>> sendMessage(int sessionId, String content) {
            return enqueue(sends);
        }

        private static <T> Single<T> enqueue(List<SingleSubject<T>> requests) {
            SingleSubject<T> request = SingleSubject.create();
            requests.add(request);
            return request;
        }
    }
}
