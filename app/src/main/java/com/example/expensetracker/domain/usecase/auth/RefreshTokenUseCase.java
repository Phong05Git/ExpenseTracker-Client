package com.example.expensetracker.domain.usecase.auth;

import com.example.expensetracker.data.remote.dto.auth.AuthResponseDto;
import com.example.expensetracker.data.session.SessionManager;
import com.example.expensetracker.domain.repository.AuthRepository;

import javax.inject.Inject;

import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;

public final class RefreshTokenUseCase {
    private final AuthRepository authRepository;
    private final SessionManager sessionManager;

    @Inject
    public RefreshTokenUseCase(
            AuthRepository authRepository,
            SessionManager sessionManager) {
        this.authRepository = authRepository;
        this.sessionManager = sessionManager;
    }

    public Single<AuthResponseDto> execute() {
        return Single.defer(() -> {
            long generation = sessionManager.getSessionGeneration();
            return Single.fromCallable(() -> {
                        SessionManager.Credentials credentials =
                                sessionManager.readCredentials(generation, authRepository.getTokenData());
                        if (credentials == null) {
                            throw new IllegalStateException("Authentication session is no longer active.");
                        }
                        return credentials.tokens().getRefreshToken();
                    })
                    .subscribeOn(Schedulers.io())
                    .flatMap(authRepository::refreshToken)
                    .map(response -> {
                        if (!sessionManager.updateCredentials(generation, authRepository.saveTokenData(response))) {
                            throw new IllegalStateException("Authentication session changed during refresh.");
                        }
                        return response;
                    });
        });
    }
}
