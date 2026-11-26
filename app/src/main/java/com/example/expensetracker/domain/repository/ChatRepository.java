package com.example.expensetracker.domain.repository;

import com.example.expensetracker.domain.common.Resource;
import com.example.expensetracker.domain.model.ChatMessage;
import com.example.expensetracker.domain.model.ChatSession;
import com.example.expensetracker.domain.model.PagedResult;

import io.reactivex.rxjava3.core.Single;

public interface ChatRepository {
    Single<Resource<PagedResult<ChatSession>>> getSessions(int page, int pageSize);

    Single<Resource<ChatSession>> createSession(String title);

    Single<Resource<PagedResult<ChatMessage>>> getMessages(int sessionId, int page, int pageSize);

    Single<Resource<ChatMessage>> sendMessage(int sessionId, String content, long generation);
}
