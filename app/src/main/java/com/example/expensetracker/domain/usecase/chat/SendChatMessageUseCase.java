package com.example.expensetracker.domain.usecase.chat;

import com.example.expensetracker.domain.common.Resource;
import com.example.expensetracker.domain.model.ChatMessage;
import com.example.expensetracker.domain.repository.ChatRepository;

import javax.inject.Inject;

import io.reactivex.rxjava3.core.Single;

public class SendChatMessageUseCase {
    private static final int MAX_MESSAGE_LENGTH = 8000;

    private final ChatRepository chatRepository;

    @Inject
    public SendChatMessageUseCase(ChatRepository chatRepository) {
        this.chatRepository = chatRepository;
    }

    public Single<Resource<ChatMessage>> execute(int sessionId, String content, long generation) {
        if (sessionId <= 0) {
            return Single.just(Resource.error(ChatInput.INVALID_SESSION));
        }
        int length = ChatInput.trimmedLength(content);
        if (length == 0) {
            return Single.just(Resource.error("Nội dung tin nhắn không được để trống."));
        }
        if (length > MAX_MESSAGE_LENGTH) {
            return Single.just(Resource.error("Nội dung tin nhắn không được vượt quá "
                    + MAX_MESSAGE_LENGTH + " ký tự."));
        }
        return chatRepository.sendMessage(sessionId, content, generation);
    }
}
