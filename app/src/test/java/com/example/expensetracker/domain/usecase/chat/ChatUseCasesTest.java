package com.example.expensetracker.domain.usecase.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;

import com.example.expensetracker.domain.common.Resource;
import com.example.expensetracker.domain.model.ChatMessage;
import com.example.expensetracker.domain.model.ChatSession;
import com.example.expensetracker.domain.model.PagedResult;
import com.example.expensetracker.domain.repository.ChatRepository;

import org.junit.Test;

import java.util.Collections;

import io.reactivex.rxjava3.core.Single;

public class ChatUseCasesTest {
    private final RecordingRepository repository = new RecordingRepository();
    private final GetChatSessionsUseCase getSessions = new GetChatSessionsUseCase(repository);
    private final CreateChatSessionUseCase createSession = new CreateChatSessionUseCase(repository);
    private final GetChatMessagesUseCase getMessages = new GetChatMessagesUseCase(repository);
    private final SendChatMessageUseCase sendMessage = new SendChatMessageUseCase(repository);

    @Test
    public void getSessionsForwardsPaginationAndReturnsRepositoryPage() {
        assertSame(repository.sessions, getSessions.execute(2, 50).blockingGet());
        assertEquals(2, repository.page);
        assertEquals(50, repository.pageSize);
        assertEquals(1, repository.calls);
    }

    @Test
    public void getSessionsRejectsInvalidPagination() {
        assertInvalid(getSessions.execute(0, 20));
        assertInvalid(getSessions.execute(1, 0));
        assertInvalid(getSessions.execute(1, 51));
    }

    @Test
    public void createSessionAcceptsOptionalTitleAndMeasuresTrimmedLength() {
        for (String title : new String[]{null, "", "  ", "\u00a0" + "a".repeat(120) + "\t"}) {
            assertSame(repository.session, createSession.execute(title).blockingGet());
            assertEquals(title, repository.text);
        }
        assertEquals(4, repository.calls);
    }

    @Test
    public void createSessionRejectsOverlongTitle() {
        assertInvalid(createSession.execute("a".repeat(121)));
    }

    @Test
    public void getMessagesForwardsSessionAndPaginationAndReturnsRepositoryPage() {
        assertSame(repository.messages, getMessages.execute(7, 3, 1).blockingGet());
        assertEquals(7, repository.sessionId);
        assertEquals(3, repository.page);
        assertEquals(1, repository.pageSize);
        assertEquals(1, repository.calls);
    }

    @Test
    public void getMessagesRejectsInvalidSessionAndPagination() {
        assertInvalid(getMessages.execute(0, 1, 30));
        assertInvalid(getMessages.execute(7, -1, 30));
        assertInvalid(getMessages.execute(7, 1, -1));
        assertInvalid(getMessages.execute(7, 1, 51));
    }

    @Test
    public void sendMessageForwardsOriginalContentAtLengthLimitAndReturnsRepositoryMessage() {
        String content = "\u0085" + "a".repeat(8000) + "\u202f";

        assertSame(repository.message, sendMessage.execute(7, content, 3L).blockingGet());
        assertEquals(7, repository.sessionId);
        assertEquals(3L, repository.generation);
        assertEquals(content, repository.text);
        assertEquals(1, repository.calls);
    }

    @Test
    public void sendMessageRejectsInvalidSessionBlankContentAndOverlongContent() {
        assertInvalid(sendMessage.execute(-1, "Test", 3L));
        assertInvalid(sendMessage.execute(7, null, 3L));
        assertInvalid(sendMessage.execute(7, "", 3L));
        assertInvalid(sendMessage.execute(7, " \t\n\u00a0\u0085\u202f", 3L));
        assertInvalid(sendMessage.execute(7, "a".repeat(8001), 3L));
    }

    @Test
    public void allUseCasesPassThroughRepositoryErrors() {
        repository.sessions = Resource.error("Session list error");
        repository.session = Resource.error("Create session error");
        repository.messages = Resource.error("Message list error");
        repository.message = Resource.error("Send message error");

        assertSame(repository.sessions, getSessions.execute(1, 20).blockingGet());
        assertSame(repository.session, createSession.execute("Test").blockingGet());
        assertSame(repository.messages, getMessages.execute(7, 1, 30).blockingGet());
        assertSame(repository.message, sendMessage.execute(7, "Test", 3L).blockingGet());
        assertEquals(4, repository.calls);
    }

    private void assertInvalid(Single<? extends Resource<?>> result) {
        Resource<?> error = result.blockingGet();
        assertEquals(Resource.Status.ERROR, error.getStatus());
        assertNotNull(error.getMessage());
        assertEquals(0, repository.calls);
    }

    private static final class RecordingRepository implements ChatRepository {
        private int calls;
        private int sessionId;
        private long generation;
        private int page;
        private int pageSize;
        private String text;

        private Resource<PagedResult<ChatSession>> sessions =
                Resource.success(new PagedResult<>(Collections.emptyList(), 2, 50, 0, 0));
        private Resource<ChatSession> session =
                Resource.success(new ChatSession(7, "Title", null, null, null));
        private Resource<PagedResult<ChatMessage>> messages =
                Resource.success(new PagedResult<>(Collections.emptyList(), 3, 1, 0, 0));
        private Resource<ChatMessage> message =
                Resource.success(new ChatMessage(8, 7, ChatMessage.ROLE_USER, "Test", null));

        @Override
        public Single<Resource<PagedResult<ChatSession>>> getSessions(int page, int pageSize) {
            calls++;
            this.page = page;
            this.pageSize = pageSize;
            return Single.just(sessions);
        }

        @Override
        public Single<Resource<ChatSession>> createSession(String title) {
            calls++;
            text = title;
            return Single.just(session);
        }

        @Override
        public Single<Resource<PagedResult<ChatMessage>>> getMessages(int sessionId, int page, int pageSize) {
            calls++;
            this.sessionId = sessionId;
            this.page = page;
            this.pageSize = pageSize;
            return Single.just(messages);
        }

        @Override
        public Single<Resource<ChatMessage>> sendMessage(int sessionId, String content, long generation) {
            calls++;
            this.sessionId = sessionId;
            this.generation = generation;
            text = content;
            return Single.just(message);
        }
    }
}
