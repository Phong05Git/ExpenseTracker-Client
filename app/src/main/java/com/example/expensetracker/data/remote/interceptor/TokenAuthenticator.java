package com.example.expensetracker.data.remote.interceptor;

import com.example.expensetracker.data.prefs.TokenManager;
import com.example.expensetracker.data.remote.api.RefreshAuthApi;
import com.example.expensetracker.data.remote.dto.auth.AuthResponseDto;
import com.example.expensetracker.data.remote.dto.auth.RefreshTokenRequestDto;
import com.example.expensetracker.data.session.SessionManager;
import com.example.expensetracker.di.RefreshAuthApiQualifier;
import com.example.expensetracker.domain.model.TokenData;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import javax.inject.Inject;
import javax.inject.Singleton;

import okhttp3.Authenticator;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okhttp3.Route;

import retrofit2.Call;

@Singleton
public final class TokenAuthenticator implements Authenticator {
    private static final long CHAT_REFRESH_WINDOW_MILLIS = TimeUnit.SECONDS.toMillis(30);
    private final TokenManager tokenManager;
    private final RefreshAuthApi refreshAuthApi;
    private final SessionManager sessionManager;
    private RefreshAttempt pending;

    private record RefreshAttempt(long generation, CompletableFuture<Boolean> result) {}

    @Inject
    public TokenAuthenticator(
            TokenManager tokenManager,
            @RefreshAuthApiQualifier RefreshAuthApi refreshAuthApi,
            SessionManager sessionManager) {
        this.tokenManager = tokenManager;
        this.refreshAuthApi = refreshAuthApi;
        this.sessionManager = sessionManager;
    }

    @Override
    public Request authenticate(
            Route route,
            Response response) throws IOException {

        Request original = response.request();
        AuthInterceptor.RequestSession owner = original.tag(AuthInterceptor.RequestSession.class);
        String failedAuthorization = original.header("Authorization");
        if (owner == null || failedAuthorization == null || responseCount(response) >= 2) {
            return null;
        }

        SessionManager.Credentials credentials = refreshCredentialsIfNeeded(owner.generation(),
                tokens -> failedAuthorization.equals("Bearer " + tokens.getAccessToken()));
        return credentials == null ? null
                : retry(original, owner.generation(), "Bearer " + credentials.tokens().getAccessToken());
    }

    SessionManager.Credentials credentialsForChatSend(long generation) {
        SessionManager.Credentials credentials = refreshCredentialsIfNeeded(generation,
                tokens -> !AccessTokenExpiry.isAfter(tokens.getAccessTokenExpiresAt(),
                        System.currentTimeMillis() + CHAT_REFRESH_WINDOW_MILLIS));
        // A successful refresh can return a token with a lifetime shorter than the refresh window.
        return credentials != null && AccessTokenExpiry.isAfter(
                credentials.tokens().getAccessTokenExpiresAt(), System.currentTimeMillis())
                ? credentials : null;
    }

    private SessionManager.Credentials refreshCredentialsIfNeeded(
            long generation, Predicate<TokenData> needsRefresh) {
        RefreshAttempt attempt;
        String refreshToken = null;
        synchronized (this) {
            SessionManager.Credentials current = readCredentials(generation);
            if (current == null) {
                return null;
            }
            if (pending != null && pending.generation() == generation) {
                attempt = pending;
            } else if (!needsRefresh.test(current.tokens())) {
                return current;
            } else {
                refreshToken = current.tokens().getRefreshToken();
                if (refreshToken == null || refreshToken.isBlank()) {
                    expireSession(generation);
                    return null;
                }
                attempt = new RefreshAttempt(generation, new CompletableFuture<>());
                pending = attempt;
            }
        }

        if (refreshToken != null) {
            boolean success = false;
            try {
                success = refresh(generation, refreshToken);
            } finally {
                synchronized (this) {
                    if (pending == attempt) {
                        pending = null;
                    }
                    attempt.result().complete(success);
                }
            }
        }
        if (!attempt.result().join()) {
            return null;
        }
        return readCredentials(generation);
    }

    private boolean refresh(long generation, String refreshToken) {
        if (!sessionManager.isCurrentSession(generation)) {
            return false;
        }
        retrofit2.Response<AuthResponseDto> refreshResponse;
        try {
            Call<AuthResponseDto> call = refreshAuthApi.refreshToken(new RefreshTokenRequestDto(refreshToken));
            refreshResponse = call.execute();
        } catch (IOException | RuntimeException failure) {
            return false;
        }
        if (!refreshResponse.isSuccessful()) {
            ResponseBody errorBody = refreshResponse.errorBody();
            if (errorBody != null) {
                errorBody.close();
            }
            expireSession(generation);
            return false;
        }

        AuthResponseDto authResponse =
                refreshResponse.body();

        if (authResponse == null
                || authResponse.getAccessToken() == null
                || authResponse.getAccessToken().isBlank()
                || authResponse.getRefreshToken() == null
                || authResponse.getRefreshToken().isBlank()
                || authResponse.getAccessTokenExpiresAt() == null
                || authResponse.getRefreshTokenExpiresAt() == null) {
            expireSession(generation);
            return false;
        }

        TokenData newTokenData =
                new TokenData(
                        authResponse.getAccessToken(),
                        authResponse.getRefreshToken(),
                        authResponse.getAccessTokenExpiresAt(),
                        authResponse.getRefreshTokenExpiresAt());

        try {
            return sessionManager.updateCredentials(generation, tokenManager.saveTokenData(newTokenData));
        } catch (RuntimeException failure) {
            expireSession(generation);
            return false;
        }
    }

    private SessionManager.Credentials readCredentials(long generation) {
        try {
            SessionManager.Credentials current =
                    sessionManager.readCredentials(generation, tokenManager.getTokenData());
            if (current == null) {
                return null;
            }
            String accessToken = current.tokens().getAccessToken();
            if (accessToken != null && !accessToken.isBlank()) {
                return current;
            }
        } catch (RuntimeException ignored) {
        }
        expireSession(generation);
        return null;
    }

    private Request retry(Request original, long generation, String authorization) {
        if (!sessionManager.isCurrentSession(generation)) {
            return null;
        }
        return original.newBuilder().header("Authorization", authorization).build();
    }

    private void expireSession(long generation) {
        try {
            sessionManager.expireSession(generation, tokenManager.clear());
        } catch (RuntimeException ignored) {
        }
    }

    private int responseCount(Response response) {
        int count = 1;

        while ((response = response.priorResponse()) != null) {
            count++;
        }

        return count;
    }
}
