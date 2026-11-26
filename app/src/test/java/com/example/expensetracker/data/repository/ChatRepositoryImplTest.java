package com.example.expensetracker.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.example.expensetracker.data.remote.api.ChatApi;
import com.example.expensetracker.data.remote.interceptor.AuthInterceptor.RequestSession;
import com.example.expensetracker.data.remote.mapper.ChatMapper;
import com.example.expensetracker.domain.common.Resource;
import com.example.expensetracker.domain.model.ChatMessage;
import com.example.expensetracker.domain.model.ChatSession;
import com.example.expensetracker.domain.model.PagedResult;

import org.junit.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import retrofit2.Retrofit;
import retrofit2.converter.gson.GsonConverterFactory;

public class ChatRepositoryImplTest {
    private final AtomicReference<Request> request = new AtomicReference<>();

    @Test
    public void sessionsKeepServerOrderAndPageMetadata() {
        PagedResult<ChatSession> page = repository(200, success(
                "{\"items\":[{\"id\":9,\"title\":\"Test\",\"lastMessagePreview\":\"Preview\","
                        + "\"createdAt\":\"created\",\"updatedAt\":\"updated\"},{\"id\":2}],"
                        + "\"page\":3,\"pageSize\":2,\"totalItems\":11,\"totalPages\":6}"))
                .getSessions(3, 2).timeout(5, TimeUnit.SECONDS).blockingGet().getData();

        assertEquals(9, page.getItems().get(0).getId());
        assertEquals(2, page.getItems().get(1).getId());
        assertEquals("Test", page.getItems().get(0).getTitle());
        assertEquals("Preview", page.getItems().get(0).getLastMessagePreview());
        assertEquals("created", page.getItems().get(0).getCreatedAt());
        assertEquals("updated", page.getItems().get(0).getUpdatedAt());
        assertEquals("Cuộc trò chuyện mới", page.getItems().get(1).getTitle());
        assertEquals("", page.getItems().get(1).getLastMessagePreview());
        assertEquals(3, page.getPage());
        assertEquals(2, page.getPageSize());
        assertEquals(11, page.getTotalItems());
        assertEquals(6, page.getTotalPages());
        assertEquals("/api/chat/sessions?page=3&pageSize=2", request.get().url().encodedPath()
                + "?" + request.get().url().encodedQuery());
    }

    @Test
    public void messagesKeepServerOrderRoleAndPageMetadata() {
        PagedResult<ChatMessage> page = repository(200, success(
                "{\"items\":[{\"id\":7,\"chatSessionId\":4,\"role\":\"user\","
                        + "\"content\":\"Question\",\"createdAt\":\"created\"},{\"id\":2,\"role\":\"assistant\"}],"
                        + "\"page\":2,\"pageSize\":2,\"totalItems\":7,\"totalPages\":4}"))
                .getMessages(4, 2, 2).timeout(5, TimeUnit.SECONDS).blockingGet().getData();

        ChatMessage first = page.getItems().get(0);
        ChatMessage second = page.getItems().get(1);
        assertEquals(7, first.getId());
        assertEquals(4, first.getChatSessionId());
        assertTrue(first.isUserMessage());
        assertEquals("Question", first.getContent());
        assertEquals("created", first.getCreatedAt());
        assertEquals(2, second.getId());
        assertTrue(second.isAssistantMessage());
        assertEquals("", second.getContent());
        assertEquals(2, page.getPage());
        assertEquals(2, page.getPageSize());
        assertEquals(7, page.getTotalItems());
        assertEquals(4, page.getTotalPages());
        assertEquals("/api/chat/sessions/4/messages", request.get().url().encodedPath());
        assertEquals("page=2&pageSize=2", request.get().url().encodedQuery());
    }

    @Test
    public void emptyAndNullItemsReturnEmptyPagesWithMetadata() {
        for (String items : Arrays.asList("[]", "null")) {
            Resource<PagedResult<ChatSession>> result = repository(200,
                    success("{\"items\":" + items + ",\"page\":5,\"pageSize\":20,"
                            + "\"totalItems\":1,\"totalPages\":1}"))
                    .getSessions(5, 20).timeout(5, TimeUnit.SECONDS).blockingGet();

            assertEquals(Resource.Status.SUCCESS, result.getStatus());
            assertTrue(result.getData().getItems().isEmpty());
            assertEquals(5, result.getData().getPage());
            assertEquals(20, result.getData().getPageSize());
            assertEquals(1, result.getData().getTotalItems());
            assertEquals(1, result.getData().getTotalPages());
        }
    }

    @Test
    public void postsSendOnlyExistingRequestFieldsAndReturnServerData() throws IOException {
        ChatSession session = repository(201, success("{\"id\":4,\"title\":\"Server title\"}"))
                .createSession("Test").timeout(5, TimeUnit.SECONDS).blockingGet().getData();
        assertEquals(4, session.getId());
        assertEquals("Server title", session.getTitle());
        assertPost("/api/chat/sessions", "{\"title\":\"Test\"}");

        ChatMessage message = repository(201, success(
                "{\"id\":8,\"chatSessionId\":4,\"role\":\"user\",\"content\":\"Server content\"}"))
                .sendMessage(4, "Hello", 3L).timeout(5, TimeUnit.SECONDS).blockingGet().getData();
        assertEquals(8, message.getId());
        assertTrue(message.isUserMessage());
        assertEquals("Server content", message.getContent());
        assertPost("/api/chat/sessions/4/messages", "{\"content\":\"Hello\"}");
        assertEquals(new RequestSession(3L), request.get().tag(RequestSession.class));
    }

    @Test
    public void httpAndInvalidEnvelopeResponsesReturnResourceErrors() {
        assertSessionError(401, success("{\"items\":[]}"));
        assertSessionError(404, "{}");
        assertSessionError(204, "");
        assertSessionError(200, "null");
        assertSessionError(200, "{\"success\":false,\"data\":{\"items\":[]}}");
        assertSessionError(200, success("null"));
        assertSessionError(200, success("{\"items\":[null]}"));
    }

    @Test
    public void connectionFailureReturnsResourceError() {
        Resource<ChatMessage> result = repository(0, "")
                .sendMessage(4, "Hello", 3L).timeout(5, TimeUnit.SECONDS).blockingGet();
        assertEquals(Resource.Status.ERROR, result.getStatus());
        assertNull(result.getData());
        assertEquals("Lỗi kết nối máy chủ.", result.getMessage());
    }

    @Test
    public void failureAfterBodyWriteIsUnconfirmedAndBodyCannotBeWrittenAgain() {
        Resource<ChatMessage> result = repository(0, "", true)
                .sendMessage(4, "Example", 3L).timeout(5, TimeUnit.SECONDS).blockingGet();

        assertEquals(Resource.Status.UNCONFIRMED, result.getStatus());
        assertNull(result.getData());
        assertTrue(request.get().body().isOneShot());
        assertThrows(IOException.class, () -> request.get().body().writeTo(new Buffer()));
    }

    @Test
    public void sendDistinguishesConfirmedRejectionFromUnusableAcknowledgment() {
        assertEquals(Resource.Status.ERROR, sendStatus(400, "{\"success\":false,\"message\":\"Rejected\"}", true));
        assertEquals(Resource.Status.ERROR, sendStatus(401, "{}", true));
        assertEquals(Resource.Status.UNCONFIRMED, sendStatus(200, "{\"message\":\"Unexpected response\"}", true));
        assertEquals(Resource.Status.UNCONFIRMED, sendStatus(408, "{}", true));
        assertEquals(Resource.Status.UNCONFIRMED, sendStatus(503, "{}", true));
        assertEquals(Resource.Status.UNCONFIRMED, sendStatus(201, "", true));
        assertEquals(Resource.Status.UNCONFIRMED, sendStatus(201, "{", true));
        assertEquals(Resource.Status.UNCONFIRMED, sendStatus(201, success(
                "{\"id\":8,\"chatSessionId\":5,\"role\":\"user\"}"), true));
    }

    private Resource.Status sendStatus(int status, String json, boolean writeBody) {
        return repository(status, json, writeBody).sendMessage(4, "Example", 3L)
                .timeout(5, TimeUnit.SECONDS).blockingGet().getStatus();
    }

    private void assertPost(String path, String json) throws IOException {
        Request sent = request.get();
        assertEquals("POST", sent.method());
        assertEquals(path, sent.url().encodedPath());
        Buffer body = new Buffer();
        sent.body().writeTo(body);
        assertEquals(json, body.readUtf8());
    }

    private void assertSessionError(int status, String json) {
        Resource<PagedResult<ChatSession>> result = repository(status, json)
                .getSessions(1, 20).timeout(5, TimeUnit.SECONDS).blockingGet();
        assertEquals(Resource.Status.ERROR, result.getStatus());
        assertNull(result.getData());
    }

    private static String success(String data) {
        return "{\"success\":true,\"data\":" + data + "}";
    }

    private ChatRepositoryImpl repository(int status, String json) {
        return repository(status, json, false);
    }

    private ChatRepositoryImpl repository(int status, String json, boolean writeBody) {
        OkHttpClient client = new OkHttpClient.Builder()
                .addInterceptor(chain -> {
                    request.set(chain.request());
                    if (writeBody) {
                        chain.request().body().writeTo(new Buffer());
                    }
                    if (status == 0) {
                        throw new IOException("Test connection failure");
                    }
                    return new Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(status)
                            .message("Test response")
                            .body(ResponseBody.create(json, MediaType.get("application/json")))
                            .build();
                })
                .build();

        ChatApi api = new Retrofit.Builder()
                .baseUrl("https://example.invalid/")
                .client(client)
                .addConverterFactory(GsonConverterFactory.create())
                .build()
                .create(ChatApi.class);
        return new ChatRepositoryImpl(api, new ChatMapper());
    }
}
