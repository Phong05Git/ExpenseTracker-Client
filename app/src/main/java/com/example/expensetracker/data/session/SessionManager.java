package com.example.expensetracker.data.session;

import com.example.expensetracker.domain.model.TokenData;

import javax.inject.Inject;
import javax.inject.Singleton;

import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Observable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.subjects.BehaviorSubject;
import io.reactivex.rxjava3.subjects.PublishSubject;
import io.reactivex.rxjava3.subjects.Subject;

@Singleton
public final class SessionManager {
    public record Credentials(long generation, TokenData tokens) {}

    private final Subject<Object> sessionExpiredSubject =
            PublishSubject.<Object>create().toSerialized();
    private final Subject<Long> sessionGenerationSubject =
            BehaviorSubject.createDefault(0L).toSerialized();

    private boolean sessionExpired;
    private boolean sessionActive;
    private long sessionGeneration;

    @Inject
    public SessionManager() {
    }

    public Observable<Object> observeSessionExpired() {
        return sessionExpiredSubject.hide();
    }

    public Observable<Long> observeSessionGeneration() {
        return sessionGenerationSubject.hide();
    }

    // The monitor covers token snapshots, durable mutations and generation changes.
    // Only local storage operations are allowed inside these methods.
    public synchronized Credentials readCredentials(Single<TokenData> readTokens) {
        if (sessionGeneration == 0) {
            TokenData tokens = readTokens.blockingGet();
            if (isMissing(tokens.getAccessToken()) || isMissing(tokens.getRefreshToken())) {
                return null;
            }
            reset();
            return new Credentials(sessionGeneration, tokens);
        }
        return readCredentials(sessionGeneration, readTokens);
    }

    public synchronized Credentials readCredentials(long generation, Single<TokenData> readTokens) {
        return isCurrentSession(generation) ? new Credentials(generation, readTokens.blockingGet()) : null;
    }

    public synchronized boolean activateSession(long generation, Completable saveTokens) {
        if (sessionGeneration != generation) {
            return false;
        }
        finishStorageMutation(saveTokens);
        reset();
        return true;
    }

    public synchronized boolean updateCredentials(long generation, Completable saveTokens) {
        if (!isCurrentSession(generation)) {
            return false;
        }
        finishStorageMutation(saveTokens);
        return true;
    }

    public synchronized boolean expireSession(long generation, Completable clearTokens) {
        // Generation zero can still own credentials persisted before process startup.
        if (sessionGeneration != generation || sessionExpired) {
            return false;
        }
        try {
            finishStorageMutation(clearTokens);
        } finally {
            notifySessionExpired();
        }
        return true;
    }

    public synchronized TokenData endSession(long generation, Single<TokenData> readTokens,
                                             Completable clearTokens) {
        if (!isCurrentSession(generation)) {
            return null;
        }
        TokenData tokens = readTokens.toMaybe().onErrorComplete().blockingGet();
        expireSession(generation, clearTokens);
        return tokens;
    }

    private static boolean isMissing(String value) {
        return value == null || value.isBlank();
    }

    private static void finishStorageMutation(Completable mutation) {
        // Keep the monitor until DataStore reports completion, even if the calling
        // HTTP request is canceled or its worker is interrupted.
        mutation.toCompletionStage(Boolean.TRUE).toCompletableFuture().join();
    }

    public synchronized void notifySessionExpired() {
        if (sessionExpired) {
            return;
        }

        sessionExpired = true;
        sessionActive = false;
        sessionGeneration++;
        sessionGenerationSubject.onNext(sessionGeneration);
        sessionExpiredSubject.onNext(new Object());
    }

    public synchronized void invalidateSession() {
        sessionGeneration++;
        sessionExpired = true;
        sessionActive = false;
        sessionGenerationSubject.onNext(sessionGeneration);
        sessionExpiredSubject.onNext(new Object());
    }

    public synchronized long getSessionGeneration() {
        return sessionGeneration;
    }

    public synchronized void reset() {
        sessionExpired = false;
        sessionActive = true;
        sessionGeneration++;
        sessionGenerationSubject.onNext(sessionGeneration);
    }

    public synchronized boolean isCurrentSession(long generation) {
        return sessionGeneration == generation && sessionActive && !sessionExpired;
    }

    public synchronized boolean isSessionActive() {
        return sessionActive && !sessionExpired;
    }

    public synchronized boolean isSessionExpired() {
        return sessionExpired;
    }
}
