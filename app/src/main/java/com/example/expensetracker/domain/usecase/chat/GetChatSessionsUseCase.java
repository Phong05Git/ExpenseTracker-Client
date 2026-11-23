package com.example.expensetracker.domain.usecase.chat;

import com.example.expensetracker.domain.common.Resource;
import com.example.expensetracker.domain.model.ChatSession;
import com.example.expensetracker.domain.model.PagedResult;
import com.example.expensetracker.domain.repository.ChatRepository;

import javax.inject.Inject;

import io.reactivex.rxjava3.core.Single;

public class GetChatSessionsUseCase {
    private final ChatRepository chatRepository;

    @Inject
    public GetChatSessionsUseCase(ChatRepository chatRepository) {
        this.chatRepository = chatRepository;
    }

    public Single<Resource<PagedResult<ChatSession>>> execute(int page, int pageSize) {
        if (!ChatInput.isValidPage(page, pageSize)) {
            return Single.just(Resource.error(ChatInput.INVALID_PAGE));
        }
        return chatRepository.getSessions(page, pageSize);
    }
}
