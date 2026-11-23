package com.example.expensetracker.data.repository;

import com.example.expensetracker.data.remote.api.ChatApi;
import com.example.expensetracker.data.remote.dto.chatbot.CreateChatSessionRequestDto;
import com.example.expensetracker.data.remote.dto.chatbot.SendChatMessageRequestDto;
import com.example.expensetracker.data.remote.dto.common.ApiResponseDto;
import com.example.expensetracker.data.remote.mapper.ChatMapper;
import com.example.expensetracker.domain.common.Resource;
import com.example.expensetracker.domain.model.ChatMessage;
import com.example.expensetracker.domain.model.ChatSession;
import com.example.expensetracker.domain.model.PagedResult;
import com.example.expensetracker.domain.repository.ChatRepository;

import java.io.IOException;
import java.util.function.Function;
import java.util.function.Supplier;

import javax.inject.Inject;

import io.reactivex.rxjava3.core.Single;
import okhttp3.ResponseBody;
import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

public class ChatRepositoryImpl implements ChatRepository {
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
    public Single<Resource<ChatMessage>> sendMessage(int sessionId, String content) {
        return request(() -> chatApi.sendMessage(sessionId, new SendChatMessageRequestDto(content)),
                chatMapper::mapMessage, "Không thể gửi tin nhắn.");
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
                            ? "Lỗi kết nối máy chủ." : errorMessage));
                }
            });
        });
    }
}
