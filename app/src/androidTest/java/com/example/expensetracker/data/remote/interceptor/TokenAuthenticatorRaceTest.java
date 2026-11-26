package com.example.expensetracker.data.remote.interceptor;

import android.content.Context;

import androidx.datastore.preferences.rxjava3.RxPreferenceDataStoreBuilder;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.example.expensetracker.data.prefs.TokenManager;
import com.example.expensetracker.data.remote.api.AuthApi;
import com.example.expensetracker.data.remote.api.RefreshAuthApi;
import com.example.expensetracker.data.repository.AuthRepositoryImpl;
import com.example.expensetracker.data.session.SessionManager;
import com.example.expensetracker.domain.model.TokenData;
import com.example.expensetracker.domain.usecase.auth.LoginUseCase;
import com.example.expensetracker.domain.usecase.auth.LogoutUseCase;
import com.example.expensetracker.security.CryptoManager;
import com.google.gson.JsonParser;

import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ProtocolException;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okio.BufferedSink;
import okio.BufferedSource;
import okio.Okio;
import retrofit2.Retrofit;
import retrofit2.converter.gson.GsonConverterFactory;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public class TokenAuthenticatorRaceTest {
    private static final int WAIT_SECONDS = 15;
    private static final String CHAT = "/api/chat/sessions";
    private static final String CALLER_TAG = "loopback chat request";
    private static final String EXPIRY = "2099-01-01T00:00:00Z";
    private static TokenManager tokens;

    private final TokenData accountA = testTokens();
    private final TokenData refreshedA = testTokens();
    private final TokenData accountB = testTokens();
    private final SessionManager sessions = new SessionManager();
    private final ExecutorService requests = Executors.newFixedThreadPool(2);
    private final CountDownLatch aRequestArrived = new CountDownLatch(1);
    private final CountDownLatch refreshArrived = new CountDownLatch(1);
    private final CountDownLatch releaseA401 = new CountDownLatch(1);
    private final CountDownLatch releaseRefresh = new CountDownLatch(1);
    private final CountDownLatch logoutArrived = new CountDownLatch(1);
    private final CountDownLatch releaseLogout = new CountDownLatch(1);
    private final CountDownLatch responseReady = new CountDownLatch(1);
    private final CountDownLatch releaseResponse = new CountDownLatch(1);
    private final AtomicInteger accountARequests = new AtomicInteger();
    private final AtomicInteger refreshedARequests = new AtomicInteger();
    private final AtomicInteger accountBRequests = new AtomicInteger();
    private final AtomicInteger refreshRequests = new AtomicInteger();
    private final AtomicInteger logoutRequests = new AtomicInteger();
    private final AtomicReference<String> serverFailure = new AtomicReference<>();
    private final ExecutorService httpWorkers = Executors.newCachedThreadPool();
    private CountDownLatch a401Received = new CountDownLatch(0);
    private boolean interruptRefresh;
    private boolean rejectRefresh;
    private boolean pauseAfterRefreshResponse;
    private boolean pauseAfterRetryBuilt;
    private boolean pauseLogout;
    private boolean rejectFirstLogout;
    private ServerSocket server;
    private OkHttpClient client;
    private LoginUseCase login;
    private LogoutUseCase logout;

    @BeforeClass
    public static void createTestTokenStore() {
        Context context = ApplicationProvider.getApplicationContext();
        tokens = new TokenManager(
                new RxPreferenceDataStoreBuilder(context, "token_authenticator_race_test").build(),
                new CryptoManager(context));
    }

    @Before
    public void activateAccountA() {
        tokens.clear().blockingAwait();
        tokens.saveTokenData(accountA).blockingAwait();
        sessions.reset();
    }

    @After
    public void releaseRequestsAndClearTestStore() throws Exception {
        releaseA401.countDown();
        releaseRefresh.countDown();
        releaseResponse.countDown();
        releaseLogout.countDown();
        if (client != null) {
            client.dispatcher().cancelAll();
        }
        if (server != null) {
            server.close();
        }
        requests.shutdownNow();
        httpWorkers.shutdownNow();
        assertTrue("Request workers did not stop", requests.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS));
        assertTrue("HTTP workers did not stop", httpWorkers.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS));
        tokens.clear().blockingAwait();
        assertTrue("Loopback server failure: " + serverFailure.get(), serverFailure.get() == null);
    }

    @Test
    public void concurrent401sRefreshAccountAOnce() throws Exception {
        a401Received = new CountDownLatch(2);
        startHttp();
        releaseA401.countDown();
        Future<Integer> first = sendChatRequest();
        Future<Integer> second = sendChatRequest();

        await(a401Received, "both account A requests to receive 401");
        await(refreshArrived, "account A refresh to reach the server");
        releaseRefresh.countDown();

        assertEquals(200, status(first));
        assertEquals(200, status(second));
        assertEquals(2, accountARequests.get());
        assertEquals(1, refreshRequests.get());
        assertEquals(2, refreshedARequests.get());
        assertStoredCredentials(refreshedA);
    }

    @Test
    public void accountA401IsNeverReplayedWithAccountB() throws Exception {
        startHttp();
        Future<Integer> original = sendChatRequest();
        await(aRequestArrived, "original request with account A credentials");
        switchToAccountB();
        releaseA401.countDown();

        int result = status(original);
        assertEquals("Account A's request was replayed with account B credentials; final HTTP " + result, 0,
                accountBRequests.get());
        assertEquals(401, result);
        assertEquals(0, refreshRequests.get());
        assertStoredCredentials(accountB);
    }

    @Test
    public void lateAccountASuccessDoesNotOverwriteAccountB() throws Exception {
        startHttp();
        releaseA401.countDown();
        Future<Integer> original = sendChatRequest();
        await(refreshArrived, "account A refresh to reach the server");
        long generationB = switchToAccountB();
        releaseRefresh.countDown();

        assertEquals(401, status(original));
        assertEquals(1, refreshRequests.get());
        assertEquals(0, refreshedARequests.get());
        assertTrue("Account B lost its active generation", sessions.isCurrentSession(generationB));
        assertStoredCredentials(accountB);
    }

    @Test
    public void lateAccountARejectionDoesNotClearAccountB() throws Exception {
        rejectRefresh = true;
        startHttp();
        releaseA401.countDown();
        Future<Integer> original = sendChatRequest();
        await(refreshArrived, "account A refresh to reach the server");
        long generationB = switchToAccountB();
        releaseRefresh.countDown();

        assertEquals(401, status(original));
        assertEquals(1, refreshRequests.get());
        boolean active = sessions.isCurrentSession(generationB);
        boolean hasCredentials = !tokens.getTokenData().onErrorComplete().isEmpty().blockingGet();
        assertTrue("Late account A rejection affected account B; active=" + active
                + ", credentialsPresent=" + hasCredentials, active && hasCredentials);
        assertStoredCredentials(accountB);
    }

    @Test
    public void refreshTransportFailureKeepsTheCurrentSession() throws Exception {
        interruptRefresh = true;
        startHttp();
        releaseA401.countDown();
        releaseRefresh.countDown();
        long generationA = sessions.getSessionGeneration();

        assertEquals(401, status(sendChatRequest()));
        assertEquals(1, refreshRequests.get());
        assertTrue("Transport failure expired the active session", sessions.isCurrentSession(generationA));
        assertStoredCredentials(accountA);
    }

    @Test
    public void explicitRefreshRejectionExpiresTheCurrentSession() throws Exception {
        rejectRefresh = true;
        startHttp();
        releaseA401.countDown();
        releaseRefresh.countDown();

        assertEquals(401, status(sendChatRequest()));
        assertEquals(1, refreshRequests.get());
        assertFalse("Rejected refresh left the session active", sessions.isSessionActive());
        assertTrue("Rejected refresh did not mark the session expired", sessions.isSessionExpired());
        assertTrue("Rejected refresh left stored credentials", tokens.getTokenData().onErrorComplete()
                .isEmpty().blockingGet());
    }

    @Test
    public void completedRefreshCannotConstructRetryAfterAccountSwitch() throws Exception {
        pauseAfterRefreshResponse = true;
        startHttp();
        releaseA401.countDown();
        releaseRefresh.countDown();
        Future<Integer> original = sendChatRequest();
        await(responseReady, "successful refresh HTTP response at the client");
        switchToAccountB();
        releaseResponse.countDown();

        assertEquals(401, status(original));
        assertEquals(1, refreshRequests.get());
        assertEquals(0, refreshedARequests.get());
        assertEquals(0, accountBRequests.get());
        assertStoredCredentials(accountB);
    }

    @Test
    public void constructedRetryCannotReachServerAfterAccountSwitch() throws Exception {
        pauseAfterRetryBuilt = true;
        startHttp();
        releaseA401.countDown();
        releaseRefresh.countDown();
        Future<Integer> original = sendChatRequest();
        await(responseReady, "retry constructed using the persisted refresh");
        assertStoredCredentials(refreshedA);
        switchToAccountB();
        releaseResponse.countDown();

        try {
            status(original);
            throw new AssertionError("Stale retry should fail before reaching the server");
        } catch (ExecutionException failure) {
            assertTrue("Expected stale request dispatch failure", failure.getCause() instanceof ProtocolException);
        }
        assertEquals(0, refreshedARequests.get());
        assertEquals(0, accountBRequests.get());
        assertStoredCredentials(accountB);
    }

    @Test
    public void pendingLogoutUsesClosingCredentialsAndDoesNotClearNewLogin() throws Exception {
        pauseLogout = true;
        startHttp();
        Future<?> pendingLogout = requests.submit(() -> logout.execute().blockingAwait());
        await(logoutArrived, "account A logout at the server");
        assertFalse("Local logout must complete before remote logout", sessions.isSessionActive());
        loginAccountB();
        releaseLogout.countDown();
        pendingLogout.get(WAIT_SECONDS, TimeUnit.SECONDS);

        assertTrue("Late logout expired account B", sessions.isSessionActive());
        assertStoredCredentials(accountB);
    }

    @Test
    public void expiredLogoutRefreshesOnlyForRemoteRevocation() throws Exception {
        rejectFirstLogout = true;
        startHttp();
        releaseRefresh.countDown();

        logout.execute().timeout(WAIT_SECONDS, TimeUnit.SECONDS).blockingAwait();

        assertEquals(2, logoutRequests.get());
        assertEquals(1, refreshRequests.get());
        assertTrue("Session reactivated during logout", sessions.isSessionExpired());
        assertTrue("Logout rotation left stored credentials", tokens.getTokenData().onErrorComplete()
                .isEmpty().blockingGet());
    }

    private void startHttp() throws IOException {
        server = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        httpWorkers.execute(this::acceptRequests);

        OkHttpClient refreshClient = new OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .addInterceptor(chain -> {
                    Response response = chain.proceed(chain.request());
                    if (pauseAfterRefreshResponse && response.isSuccessful()) {
                        pauseResponse();
                    }
                    return response;
                })
                .build();
        RefreshAuthApi refreshApi = retrofit(refreshClient).create(RefreshAuthApi.class);
        TokenAuthenticator authenticator = new TokenAuthenticator(tokens, refreshApi, sessions);
        AuthInterceptor interceptor = new AuthInterceptor(tokens, sessions, authenticator);
        client = new OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .addInterceptor(interceptor)
                .authenticator((route, response) -> {
                    Request retry = authenticator.authenticate(route, response);
                    if (pauseAfterRetryBuilt && retry != null) {
                        pauseResponse();
                    }
                    return retry;
                })
                .addNetworkInterceptor(interceptor::guardSession)
                .addNetworkInterceptor(chain -> {
                    Request request = chain.request();
                    boolean chat = CHAT.equals(request.url().encodedPath());
                    if (chat) {
                        assertEquals(CALLER_TAG, request.tag(String.class));
                    }
                    Response response = chain.proceed(request);
                    if (chat && response.code() == 401
                            && hasBearer(response.request().header("Authorization"), accountA)) {
                        a401Received.countDown();
                    }
                    return response;
                })
                .build();
        AuthRepositoryImpl repository = new AuthRepositoryImpl(retrofit(client).create(AuthApi.class), tokens);
        login = new LoginUseCase(repository, sessions);
        logout = new LogoutUseCase(repository, sessions);
    }

    private Retrofit retrofit(OkHttpClient httpClient) {
        return new Retrofit.Builder()
                .baseUrl("http://127.0.0.1:" + server.getLocalPort() + "/")
                .client(httpClient)
                .addConverterFactory(GsonConverterFactory.create())
                .build();
    }

    private long switchToAccountB() {
        logout.execute().timeout(WAIT_SECONDS, TimeUnit.SECONDS).blockingAwait();
        return loginAccountB();
    }

    private long loginAccountB() {
        assertNotNull(login.execute("synthetic-account-b", UUID.randomUUID().toString())
                .timeout(WAIT_SECONDS, TimeUnit.SECONDS).blockingGet());
        assertTrue("Account B did not become active", sessions.isSessionActive());
        assertStoredCredentials(accountB);
        return sessions.getSessionGeneration();
    }

    private void pauseResponse() throws IOException {
        responseReady.countDown();
        try {
            await(releaseResponse, "client response release");
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IOException("Test response interrupted");
        }
    }

    private Future<Integer> sendChatRequest() {
        Request request = new Request.Builder()
                .url("http://127.0.0.1:" + server.getLocalPort() + CHAT)
                .tag(String.class, CALLER_TAG)
                .build();
        return requests.submit(() -> {
            try (Response response = client.newCall(request).execute()) {
                return response.code();
            }
        });
    }

    private void assertStoredCredentials(TokenData expected) {
        TokenData stored = tokens.getTokenData().blockingGet();
        assertTrue("Unexpected stored access credential", expected.getAccessToken().equals(stored.getAccessToken()));
        assertTrue("Unexpected stored refresh credential", expected.getRefreshToken().equals(stored.getRefreshToken()));
    }

    private void acceptRequests() {
        try {
            while (!server.isClosed()) {
                Socket socket = server.accept();
                httpWorkers.execute(() -> respond(socket));
            }
        } catch (SocketException failure) {
            if (!server.isClosed()) {
                serverFailure.compareAndSet(null, failure.getClass().getSimpleName());
            }
        } catch (IOException failure) {
            serverFailure.compareAndSet(null, failure.getClass().getSimpleName());
        }
    }

    private void respond(Socket socket) {
        try (Socket connection = socket) {
            connection.setSoTimeout((int) TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
            BufferedSource input = Okio.buffer(Okio.source(connection));
            BufferedSink output = Okio.buffer(Okio.sink(connection));
            String requestLine = input.readUtf8Line();
            if (requestLine == null) {
                // OkHttp can establish TCP before the session guard rejects the HTTP exchange.
                return;
            }
            String path = requestLine.split(" ")[1];
            String authorization = null;
            int length = 0;
            for (String line = input.readUtf8LineStrict(); !line.isEmpty(); line = input.readUtf8LineStrict()) {
                int separator = line.indexOf(':');
                String name = line.substring(0, separator);
                String value = line.substring(separator + 1).trim();
                if ("Authorization".equalsIgnoreCase(name)) {
                    authorization = value;
                } else if ("Content-Length".equalsIgnoreCase(name)) {
                    length = Integer.parseInt(value);
                }
            }
            String body = input.readUtf8(length);
            switch (path) {
                case CHAT -> respondToChat(output, authorization);
                case "/api/auth/logout" -> {
                    TokenData closing = hasBearer(authorization, refreshedA) ? refreshedA : accountA;
                    assertTrue("Logout used a different account", hasBearer(authorization, closing));
                    String refresh = JsonParser.parseString(body).getAsJsonObject().get("refreshToken").getAsString();
                    assertTrue("Logout used mismatched credentials", closing.getRefreshToken().equals(refresh));
                    int call = logoutRequests.incrementAndGet();
                    if (rejectFirstLogout) {
                        assertTrue("Logout retry used the wrong credential version",
                                (call == 1 && closing == accountA) || (call == 2 && closing == refreshedA));
                        if (call == 1) {
                            writeHttp(output, "401 Unauthorized", "{}");
                            return;
                        }
                    }
                    logoutArrived.countDown();
                    if (pauseLogout) {
                        await(releaseLogout, "logout response release");
                    }
                    writeHttp(output, "204 No Content", "");
                }
                case "/api/auth/login" -> writeHttp(output, "200 OK", tokenJson(accountB));
                case "/api/auth/refresh" -> {
                    String refresh = JsonParser.parseString(body).getAsJsonObject().get("refreshToken").getAsString();
                    assertTrue("Refresh request carried an unexpected credential", accountA.getRefreshToken().equals(refresh));
                    refreshRequests.incrementAndGet();
                    refreshArrived.countDown();
                    await(releaseRefresh, "refresh response release");
                    if (interruptRefresh) {
                        // Close the socket without writing an HTTP response.
                        return;
                    }
                    if (rejectRefresh) {
                        writeHttp(output, "401 Unauthorized", "{}");
                    } else {
                        writeHttp(output, "200 OK", tokenJson(refreshedA));
                    }
                }
                default -> throw new AssertionError("Unexpected loopback route");
            }
        } catch (Exception | AssertionError failure) {
            serverFailure.compareAndSet(null, failure.getClass().getSimpleName());
        }
    }

    private void respondToChat(BufferedSink output, String authorization) throws Exception {
        if (hasBearer(authorization, accountA)) {
            accountARequests.incrementAndGet();
            aRequestArrived.countDown();
            await(releaseA401, "original 401 response release");
            writeHttp(output, "401 Unauthorized", "{}");
        } else if (hasBearer(authorization, refreshedA)) {
            refreshedARequests.incrementAndGet();
            writeHttp(output, "200 OK", "{}");
        } else if (hasBearer(authorization, accountB)) {
            accountBRequests.incrementAndGet();
            writeHttp(output, "200 OK", "{}");
        } else {
            throw new AssertionError("Unexpected protected-request identity");
        }
    }

    private static boolean hasBearer(String authorization, TokenData account) {
        return ("Bearer " + account.getAccessToken()).equals(authorization);
    }

    private static void writeHttp(BufferedSink output, String status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        output.writeUtf8("HTTP/1.1 " + status + "\r\nContent-Type: application/json\r\nContent-Length: "
                + bytes.length + "\r\nConnection: close\r\n\r\n");
        output.write(bytes).flush();
    }

    private static String tokenJson(TokenData data) {
        return "{\"accessToken\":\"" + data.getAccessToken()
                + "\",\"refreshToken\":\"" + data.getRefreshToken()
                + "\",\"accessTokenExpiresAt\":\"" + data.getAccessTokenExpiresAt()
                + "\",\"refreshTokenExpiresAt\":\"" + data.getRefreshTokenExpiresAt() + "\"}";
    }

    private static TokenData testTokens() {
        return new TokenData(UUID.randomUUID().toString(), UUID.randomUUID().toString(), EXPIRY, EXPIRY);
    }

    private static void await(CountDownLatch latch, String event) throws InterruptedException {
        assertTrue("Timed out waiting for " + event, latch.await(WAIT_SECONDS, TimeUnit.SECONDS));
    }

    private static int status(Future<Integer> request) throws Exception {
        return request.get(WAIT_SECONDS, TimeUnit.SECONDS);
    }
}
