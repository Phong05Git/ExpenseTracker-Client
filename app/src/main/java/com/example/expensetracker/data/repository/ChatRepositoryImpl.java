package com.example.expensetracker.data.repository;

import com.example.expensetracker.data.remote.api.ChatApi;
import com.example.expensetracker.data.remote.dto.chatbot.ChatMessageDto;
import com.example.expensetracker.data.remote.dto.chatbot.CreateChatSessionRequestDto;
import com.example.expensetracker.data.remote.dto.chatbot.SendChatMessageRequestDto;
import com.example.expensetracker.data.remote.dto.common.ApiResponseDto;
import com.example.expensetracker.data.remote.interceptor.AuthInterceptor.RequestSession;
import com.example.expensetracker.data.remote.mapper.ChatMapper;
import com.example.expensetracker.domain.common.Resource;
import com.example.expensetracker.domain.model.ChatMessage;
import com.example.expensetracker.domain.model.ChatSession;
import com.example.expensetracker.domain.model.PagedResult;
import com.example.expensetracker.domain.repository.ChatRepository;
import com.google.gson.Gson;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Supplier;

import javax.inject.Inject;

import io.reactivex.rxjava3.core.Single;
import okhttp3.MediaType;
import okhttp3.RequestBody;
import okhttp3.ResponseBody;
import okio.BufferedSink;
import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

public class ChatRepositoryImpl implements ChatRepository {
    private static final Gson GSON = new Gson();
    private static final MediaType JSON = MediaType.get("application/json; charset=UTF-8");
    private static final String CONNECTION_ERROR = "Lỗi kết nối máy chủ.";
    private static final String SEND_ERROR = "Không thể gửi tin nhắn.";
    private final ChatApi chatApi;
    private final ChatMapper chatMapper;

    @Inject
    public ChatRepositoryImpl(ChatApi chatApi, ChatMapper chatMapper) {
        this.chatApi = chatApi;
        this.chatMapper = chatMapper;
    }

    @Override
    public Single<Resource<PagedResult<ChatSession>>> getSessions(int page, int pageSize) {
        return request(() -> chatApi.getSessions(page, pageSize), chatMapper::mapSessions,
                "Không thể tải danh sách phiên chat.");
    }

    @Override
    public Single<Resource<ChatSession>> createSession(String title) {
        return request(() -> chatApi.createSession(new CreateChatSessionRequestDto(title)),
                chatMapper::mapSession, "Không thể tạo phiên chat.");
    }

    @Override
    public Single<Resource<PagedResult<ChatMessage>>> getMessages(int sessionId, int page, int pageSize) {
        return request(() -> chatApi.getMessages(sessionId, page, pageSize), chatMapper::mapMessages,
                "Không thể tải danh sách tin nhắn.");
    }

    @Override
    public Single<Resource<ChatMessage>> sendMessage(int sessionId, String content, long generation) {
        return Single.create(emitter -> {
            SendBody body = new SendBody(GSON.toJson(new SendChatMessageRequestDto(content)));
            Call<ApiResponseDto<ChatMessageDto>> call =
                    chatApi.sendMessage(sessionId, body, new RequestSession(generation));
            emitter.setCancellable(call::cancel);
            call.enqueue(new Callback<>() {
                @Override
                public void onResponse(Call<ApiResponseDto<ChatMessageDto>> call,
                                       Response<ApiResponseDto<ChatMessageDto>> response) {
                    ResponseBody errorBody = response.errorBody();
                    if (errorBody != null) {
                        errorBody.close();
                    }
                    if (!emitter.isDisposed()) {
                        emitter.onSuccess(classifySend(response, sessionId));
                    }
                }

                @Override
                public void onFailure(Call<ApiResponseDto<ChatMessageDto>> call, Throwable failure) {
                    emitter.onSuccess(body.started.get() ? Resource.unconfirmed()
                            : Resource.error(failure instanceof IOException ? CONNECTION_ERROR : SEND_ERROR));
                }
            });
        });
    }

    private Resource<ChatMessage> classifySend(Response<ApiResponseDto<ChatMessageDto>> response,
                                               int sessionId) {
        int code = response.code();
        ApiResponseDto<ChatMessageDto> body = response.body();
        if (code >= 400 && code < 500 && code != 408) {
            return Resource.error(SEND_ERROR);
        }
        if (code != 201 || body == null || !body.isSuccess() || body.getData() == null) {
            return Resource.unconfirmed();
        }
        ChatMessage message = chatMapper.mapMessage(body.getData());
        return message.getId() > 0 && message.getChatSessionId() == sessionId && message.isUserMessage()
                && !message.getContent().isBlank()
                ? Resource.success(message) : Resource.unconfirmed();
    }

    private static final class SendBody extends RequestBody {
        private final RequestBody json;
        private final AtomicBoolean started = new AtomicBoolean();

        SendBody(String content) {
            json = RequestBody.create(content, JSON);
        }

        @Override
        public MediaType contentType() {
            return JSON;
        }

        @Override
        public long contentLength() throws IOException {
            return json.contentLength();
        }

        @Override
        public boolean isOneShot() {
            return true;
        }

        @Override
        public void writeTo(BufferedSink sink) throws IOException {
            if (!started.compareAndSet(false, true)) {
                throw new IOException("Chat send body cannot be written twice.");
            }
            json.writeTo(sink);
        }
    }

    private <D, T> Single<Resource<T>> request(
            Supplier<Call<ApiResponseDto<D>>> newCall, Function<D, T> mapper, String errorMessage) {
        return Single.create(emitter -> {
            Call<ApiResponseDto<D>> call = newCall.get();
            emitter.setCancellable(call::cancel);
            call.enqueue(new Callback<ApiResponseDto<D>>() {
                @Override
                public void onResponse(Call<ApiResponseDto<D>> call, Response<ApiResponseDto<D>> response) {
                    ResponseBody errorBody = response.errorBody();
                    if (errorBody != null) {
                        errorBody.close();
                    }
                    if (emitter.isDisposed()) {
                        return;
                    }
                    ApiResponseDto<D> body = response.body();
                    if (!response.isSuccessful() || body == null || !body.isSuccess()
                            || body.getData() == null) {
                        emitter.onSuccess(Resource.error(errorMessage));
                        return;
                    }
                    T mapped;
                    try {
                        mapped = mapper.apply(body.getData());
                    } catch (IllegalArgumentException e) {
                        emitter.onSuccess(Resource.error(errorMessage));
                        return;
                    }
                    emitter.onSuccess(Resource.success(mapped));
                }

                @Override
                public void onFailure(Call<ApiResponseDto<D>> call, Throwable failure) {
                    emitter.onSuccess(Resource.error(failure instanceof IOException
                            ? CONNECTION_ERROR : errorMessage));
                }
            });
        });
    }
}
