package com.example.expensetracker.domain.usecase.auth;

import com.example.expensetracker.data.session.SessionManager;
import com.example.expensetracker.domain.repository.AuthRepository;

import javax.inject.Inject;

import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.schedulers.Schedulers;
import retrofit2.HttpException;

public final class LogoutUseCase {
    private final AuthRepository authRepository;
    private final SessionManager sessionManager;

    @Inject
    public LogoutUseCase(
            AuthRepository authRepository,
            SessionManager sessionManager) {
        this.authRepository = authRepository;
        this.sessionManager = sessionManager;
    }

    public Completable execute() {
        return Completable.defer(() -> {
            long generation = sessionManager.getSessionGeneration();
            return Maybe.fromCallable(() -> sessionManager.endSession(
                            generation, authRepository.getTokenData(), authRepository.clearTokenData()))
                    .subscribeOn(Schedulers.io())
                    .flatMapCompletable(tokens -> {
                        if (tokens.getAccessToken() == null || tokens.getRefreshToken() == null) {
                            return Completable.complete();
                        }
                        return authRepository.logout(tokens.getAccessToken(), tokens.getRefreshToken())
                                .onErrorResumeNext(failure -> {
                                    if (failure instanceof HttpException http && http.code() == 401) {
                                        // Revoke the closing session with its own rotated credentials.
                                        // Never publish these credentials to the device session.
                                        return authRepository.refreshToken(tokens.getRefreshToken())
                                                .flatMapCompletable(rotated -> authRepository.logout(
                                                        rotated.getAccessToken(), rotated.getRefreshToken()));
                                    }
                                    return Completable.error(failure);
                                })
                                .onErrorComplete();
                    });
        });
    }
}
