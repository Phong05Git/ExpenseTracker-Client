package com.example.expensetracker.data.remote.mapper;

import com.example.expensetracker.data.remote.dto.chatbot.ChatMessageDto;
import com.example.expensetracker.data.remote.dto.chatbot.ChatSessionDto;
import com.example.expensetracker.data.remote.dto.common.PagedResultDto;
import com.example.expensetracker.domain.model.ChatMessage;
import com.example.expensetracker.domain.model.ChatSession;
import com.example.expensetracker.domain.model.PagedResult;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import javax.inject.Inject;

public class ChatMapper {
    @Inject
    public ChatMapper() {
    }

    public ChatSession mapSession(ChatSessionDto dto) {
        return new ChatSession(dto.getId(), dto.getTitle(), dto.getLastMessagePreview(),
                dto.getCreatedAt(), dto.getUpdatedAt());
    }

    public ChatMessage mapMessage(ChatMessageDto dto) {
        return new ChatMessage(dto.getId(), dto.getChatSessionId(), dto.getRole(),
                dto.getContent(), dto.getCreatedAt());
    }

    public PagedResult<ChatSession> mapSessions(PagedResultDto<ChatSessionDto> dto) {
        return mapPage(dto, this::mapSession);
    }

    public PagedResult<ChatMessage> mapMessages(PagedResultDto<ChatMessageDto> dto) {
        return mapPage(dto, this::mapMessage);
    }

    private <D, T> PagedResult<T> mapPage(PagedResultDto<D> dto, Function<D, T> mapper) {
        List<T> items = new ArrayList<>();
        if (dto.getItems() != null) {
            for (D item : dto.getItems()) {
                if (item == null) {
                    throw new IllegalArgumentException("Trang chat chứa phần tử null.");
                }
                items.add(mapper.apply(item));
            }
        }
        return new PagedResult<>(items, dto.getPage(), dto.getPageSize(),
                dto.getTotalItems(), dto.getTotalPages());
    }
}
