package com.example.expensetracker.domain.usecase.chat;

import com.example.expensetracker.domain.common.Resource;
import com.example.expensetracker.domain.model.ChatSession;
import com.example.expensetracker.domain.repository.ChatRepository;

import javax.inject.Inject;

import io.reactivex.rxjava3.core.Single;

public class CreateChatSessionUseCase {
    private static final int MAX_TITLE_LENGTH = 120;

    private final ChatRepository chatRepository;

    @Inject
    public CreateChatSessionUseCase(ChatRepository chatRepository) {
        this.chatRepository = chatRepository;
    }

    public Single<Resource<ChatSession>> execute(String title) {
        if (ChatInput.trimmedLength(title) > MAX_TITLE_LENGTH) {
            return Single.just(Resource.error("Tiêu đề phiên chat không được vượt quá "
                    + MAX_TITLE_LENGTH + " ký tự."));
        }
        return chatRepository.createSession(title);
    }
}
