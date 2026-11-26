package com.example.expensetracker.domain.usecase.auth;

import com.example.expensetracker.data.remote.dto.auth.AuthResponseDto;
import com.example.expensetracker.data.session.SessionManager;
import com.example.expensetracker.domain.repository.AuthRepository;

import javax.inject.Inject;

import io.reactivex.rxjava3.core.Single;

public final class LoginUseCase {
    private final AuthRepository authRepository;
    private final SessionManager sessionManager;

    @Inject
    public LoginUseCase(
            AuthRepository authRepository,
            SessionManager sessionManager) {
        this.authRepository = authRepository;
        this.sessionManager = sessionManager;
    }

    public Single<AuthResponseDto> execute(
            String username,
            String password) {
        return Single.defer(() -> {
            long generation = sessionManager.getSessionGeneration();
            return authRepository.login(username, password)
                    .map(response -> {
                        if (!sessionManager.activateSession(generation, authRepository.saveTokenData(response))) {
                            throw new IllegalStateException("Authentication session changed during login.");
                        }
                        return response;
                    });
        });
    }
}
