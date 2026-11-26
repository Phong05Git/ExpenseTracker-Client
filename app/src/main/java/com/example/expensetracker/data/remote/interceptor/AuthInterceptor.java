package com.example.expensetracker.data.remote.interceptor;

import com.example.expensetracker.data.prefs.TokenManager;
import com.example.expensetracker.data.session.SessionManager;

import java.io.IOException;
import java.net.ProtocolException;

import javax.inject.Inject;
import javax.inject.Singleton;

import okhttp3.Interceptor;
import okhttp3.Request;
import okhttp3.Response;

@Singleton
public final class AuthInterceptor implements Interceptor {
    public record RequestSession(long generation) {}

    private final TokenManager tokenManager;
    private final SessionManager sessionManager;
    private final TokenAuthenticator tokenAuthenticator;

    @Inject
    public AuthInterceptor(TokenManager tokenManager, SessionManager sessionManager,
                           TokenAuthenticator tokenAuthenticator) {
        this.tokenManager = tokenManager;
        this.sessionManager = sessionManager;
        this.tokenAuthenticator = tokenAuthenticator;
    }

    @Override
    public Response intercept(Chain chain) throws IOException {
        Request originalRequest = chain.request();

        String path = originalRequest.url().encodedPath();

        if (path.equals("/api/auth/login")
                || path.equals("/api/auth/register")
                || path.equals("/api/auth/refresh")
                || path.equals("/api/auth/logout")) {
            // Logout supplies the closing session's bearer explicitly.
            return chain.proceed(originalRequest);
        }

        RequestSession owner = originalRequest.tag(RequestSession.class);
        if (owner != null) {
            SessionManager.Credentials credentials = tokenAuthenticator.credentialsForChatSend(owner.generation());
            if (credentials == null || !sessionManager.isCurrentSession(owner.generation())) {
                throw new ProtocolException("Chat send credentials unavailable before dispatch.");
            }
            return chain.proceed(originalRequest.newBuilder()
                    .header("Authorization", "Bearer " + credentials.tokens().getAccessToken())
                    .build());
        }

        SessionManager.Credentials credentials;
        try {
            credentials = sessionManager.readCredentials(tokenManager.getTokenData());
        } catch (RuntimeException failure) {
            credentials = null;
        }
        String accessToken = credentials == null ? null : credentials.tokens().getAccessToken();

        if (accessToken == null || accessToken.isBlank()) {
            return chain.proceed(originalRequest.newBuilder().removeHeader("Authorization").build());
        }

        Request authenticatedRequest = originalRequest
                .newBuilder()
                .tag(RequestSession.class, new RequestSession(credentials.generation()))
                .header("Authorization", "Bearer " + accessToken)
                .build();

        return chain.proceed(authenticatedRequest);
    }

    public Response guardSession(Chain chain) throws IOException {
        Request request = chain.request();
        RequestSession owner = request.tag(RequestSession.class);
        if (owner != null && !sessionManager.isCurrentSession(owner.generation())) {
            throw new ProtocolException("Authentication session changed before dispatch.");
        }
        return chain.proceed(request);
    }
}
