package com.example.expensetracker.domain.usecase.chat;

import com.example.expensetracker.domain.common.Resource;
import com.example.expensetracker.domain.model.ChatMessage;
import com.example.expensetracker.domain.model.PagedResult;
import com.example.expensetracker.domain.repository.ChatRepository;

import javax.inject.Inject;

import io.reactivex.rxjava3.core.Single;

public class GetChatMessagesUseCase {
    private final ChatRepository chatRepository;

    @Inject
    public GetChatMessagesUseCase(ChatRepository chatRepository) {
        this.chatRepository = chatRepository;
    }

    public Single<Resource<PagedResult<ChatMessage>>> execute(int sessionId, int page, int pageSize) {
        if (sessionId <= 0) {
            return Single.just(Resource.error(ChatInput.INVALID_SESSION));
        }
        if (!ChatInput.isValidPage(page, pageSize)) {
            return Single.just(Resource.error(ChatInput.INVALID_PAGE));
        }
        return chatRepository.getMessages(sessionId, page, pageSize);
    }
}
