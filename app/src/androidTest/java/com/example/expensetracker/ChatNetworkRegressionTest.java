package com.example.expensetracker;

import android.view.View;
import android.widget.EditText;
import android.widget.TextView;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.example.expensetracker.data.remote.api.ChatApi;
import com.example.expensetracker.data.remote.api.RefreshAuthApi;
import com.example.expensetracker.data.remote.interceptor.AuthInterceptor;
import com.example.expensetracker.data.remote.interceptor.TokenAuthenticator;
import com.example.expensetracker.data.remote.mapper.ChatMapper;
import com.example.expensetracker.data.repository.ChatRepositoryImpl;
import com.example.expensetracker.domain.common.Resource;
import com.example.expensetracker.domain.model.ChatMessage;
import com.example.expensetracker.domain.model.ChatSession;
import com.example.expensetracker.domain.model.TokenData;
import com.example.expensetracker.presentation.viewmodel.ChatPageState;
import com.example.expensetracker.presentation.viewmodel.ChatViewModel;
import com.google.gson.JsonParser;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import io.reactivex.rxjava3.observers.TestObserver;
import okhttp3.Call;
import okhttp3.EventListener;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okio.BufferedSink;
import okio.BufferedSource;
import okio.Okio;
import retrofit2.Retrofit;
import retrofit2.converter.gson.GsonConverterFactory;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public class ChatNetworkRegressionTest {
    private static final int WAIT_SECONDS = 15;
    private static final int SESSION_A = 101;
    private static final int OTHER_SESSION_A = 102;
    private static final int SESSION_B = 201;
    private static final String DRAFT = "synthetic chat test";
    private static final String SESSIONS = "/api/chat/sessions";
    private static final String TIME = "2026-11-24T00:00:00Z";
    private static final String VALID_TOKEN_EXPIRY = "2099-01-01T00:00:00Z";
    private static final String EXPIRED_TOKEN = "2000-01-01T00:00:00Z";
    private static final int REFRESHED_A = 3;
    private final TokenData tokensA = syntheticTokens();
    private final TokenData tokensB = syntheticTokens();
    private final TokenData rotatedA = syntheticTokens();
    private final Gate delayed = new Gate();
    private final List<Integer> requestedMessagePages = new CopyOnWriteArrayList<>();
    private final List<Integer> requestedSessionPages = new CopyOnWriteArrayList<>();
    private final AtomicBoolean sessionMoved = new AtomicBoolean();
    private final AtomicInteger failedPages = new AtomicInteger();
    private final List<Integer> commits = new CopyOnWriteArrayList<>();
    private final List<Integer> sentAs = new CopyOnWriteArrayList<>();
    private final List<ChatViewModel.State> observed = new ArrayList<>();
    private final AtomicInteger refreshRequests = new AtomicInteger();
    private final AtomicInteger postBodiesRead = new AtomicInteger();
    private final AtomicInteger postBodyStarts = new AtomicInteger();
    private final AtomicInteger authRetryOffers = new AtomicInteger();
    private final AtomicInteger createdSessions = new AtomicInteger();
    private final List<String> wireEvents = new CopyOnWriteArrayList<>();
    private boolean rejectRefresh;
    private boolean pauseRefresh;
    private ExpenseTrackerApplication app;
    private ActivityScenario<MainActivity> scenario;
    private Loopback server;
    private HistoryAfterLoss historyAfterLoss = HistoryAfterLoss.COMMITTED;

    private enum Fault {
        NONE, LOST_ACK, PAGE_TWO, SHORT_TAIL, SESSION_PAGE_TWO, DELAYED_GET, MOVING_OFFSET, DELAYED_POST, SWITCH_ACCOUNT,
        EXPIRED_POST, EARLY_401, DROP_BEFORE_BODY, DROP_AFTER_BODY_START, DROP_REFRESH_RESPONSE
    }

    private enum HistoryAfterLoss {
        COMMITTED, EMPTY, CONNECTION_LOST
    }

    @Before
    public void setUp() {
        assertEquals("Expected the Debug loopback endpoint", "http://localhost:5080/", BuildConfig.API_BASE_URL);
        app = ApplicationProvider.getApplicationContext();
        activate(tokensA);
    }

    @After
    public void tearDown() throws Exception {
        delayed.release.countDown();
        try {
            if (scenario != null) {
                scenario.close();
            }
        } finally {
            try {
                if (server != null) {
                    server.close();
                }
            } finally {
                if (app != null) {
                    app.sessionManager.expireSession(app.sessionManager.getSessionGeneration(), app.tokenManager.clear());
                }
            }
        }
    }

    @Test
    public void confirmed201ShowsOneMessageAndClearsTheDraft() throws Exception {
        openChat(Fault.NONE);
        openFirstSession();
        submit();

        assertEquals(List.of(1001), messageIds(awaitState(s -> status(s) == Resource.Status.SUCCESS)));
        scenario.onActivity(activity -> {
            assertEquals(0, draft(activity).getText().length());
            assertFalse(activity.findViewById(R.id.btnSendMessage).isEnabled());
        });
        assertEquals(List.of(1001), commits);
        assertEquals(List.of(1), sentAs);
        assertEquals(0, refreshRequests.get());
        assertEquals(List.of("POST"), wireEvents);
    }

    @Test
    public void g1ExpiredTokenRefreshesBeforeOneSendAndConfirmsOneMessage() throws Exception {
        activateAWithExpiry(EXPIRED_TOKEN);
        openChat(Fault.NONE);
        openFirstSession();
        submit();

        assertEquals(List.of(1001), messageIds(awaitState(s -> status(s) == Resource.Status.SUCCESS)));
        scenario.onActivity(activity -> assertEquals(0, draft(activity).getText().length()));
        assertStoredTokens(rotatedA);
        assertEquals(List.of("refresh", "POST"), wireEvents);
        assertEquals(List.of(REFRESHED_A), sentAs);
        assertEquals(List.of(1001), commits);
    }

    @Test
    public void g2NearExpiryRefreshesBeforePostWhileOriginalTokenIsStillValid() throws Exception {
        server = new Loopback(Fault.NONE);
        Instant expiry = Instant.now().plusSeconds(25);
        activateAWithExpiry(expiry.toString());
        Resource<ChatMessage> result = sendDirect(directRepository(false));

        assertTrue("Fixture must complete while the original token is still valid", Instant.now().isBefore(expiry));
        assertEquals(Resource.Status.SUCCESS, result.getStatus());
        assertEquals(List.of("refresh", "POST"), wireEvents);
        assertEquals(List.of(REFRESHED_A), sentAs);
    }

    @Test
    public void g3OverlappingSendsInOneGenerationUseOneRefresh() throws Exception {
        activateAWithExpiry(EXPIRED_TOKEN);
        pauseRefresh = true;
        server = new Loopback(Fault.NONE);
        CountDownLatch entered = new CountDownLatch(2);
        ChatRepositoryImpl repository = directRepository(false, chain -> {
            entered.countDown();
            return chain.proceed(chain.request());
        }, chain -> chain.proceed(chain.request()));
        long generation = app.sessionManager.getSessionGeneration();
        TestObserver<Resource<ChatMessage>> first = repository.sendMessage(SESSION_A, DRAFT, generation).test();
        await(delayed.entered, "first refresh at loopback");
        TestObserver<Resource<ChatMessage>> second = repository.sendMessage(OTHER_SESSION_A, DRAFT, generation).test();
        await(entered, "both sends in the interceptor chain");
        delayed.release.countDown();

        assertSendResult(first, Resource.Status.SUCCESS);
        assertSendResult(second, Resource.Status.SUCCESS);
        assertEquals(List.of("refresh", "POST", "POST"), wireEvents);
        assertEquals(List.of(REFRESHED_A, REFRESHED_A), sentAs);
        assertEquals(List.of(1001, 1002), commits.stream().sorted().collect(Collectors.toList()));
    }

    @Test
    public void g4RejectedPreSendRefreshExpiresSessionWithoutTransmittingPost() throws Exception {
        activateAWithExpiry(EXPIRED_TOKEN);
        rejectRefresh = true;
        server = new Loopback(Fault.NONE);

        assertEquals(Resource.Status.ERROR, sendDirect(directRepository(false)).getStatus());
        assertTrue(app.sessionManager.isSessionExpired());
        assertTrue(app.tokenManager.getTokenData().onErrorComplete().isEmpty().blockingGet());
        assertRefreshWithoutPost();
    }

    @Test
    public void g5PreSendRefreshTransportFailureDoesNotTransmitPost() throws Exception {
        activateAWithExpiry(EXPIRED_TOKEN);
        server = new Loopback(Fault.DROP_REFRESH_RESPONSE);
        long generation = app.sessionManager.getSessionGeneration();

        assertEquals(Resource.Status.ERROR, sendDirect(directRepository(false)).getStatus());
        assertTrue(app.sessionManager.isCurrentSession(generation));
        assertStoredTokens(tokensA);
        assertRefreshWithoutPost();
    }

    @Test
    public void g6AccountSwitchDuringPreSendRefreshDoesNotTransmitPost() throws Exception {
        activateAWithExpiry(EXPIRED_TOKEN);
        pauseRefresh = true;
        server = new Loopback(Fault.NONE);
        TestObserver<Resource<ChatMessage>> post = directRepository(false)
                .sendMessage(SESSION_A, DRAFT, app.sessionManager.getSessionGeneration()).test();
        await(delayed.entered, "pre-send refresh for account A");
        activate(tokensB);
        long generation = app.sessionManager.getSessionGeneration();
        delayed.release.countDown();

        assertSendResult(post, Resource.Status.ERROR);
        assertTrue(app.sessionManager.isCurrentSession(generation));
        assertStoredTokens(tokensB);
        assertRefreshWithoutPost();
    }

    @Test
    public void g7AccountSwitchAfterValidationBlocksPostAtNetworkGuard() throws Exception {
        server = new Loopback(Fault.NONE);
        ChatRepositoryImpl repository = directRepository(false, chain -> chain.proceed(chain.request()), chain -> {
            delayed.entered.countDown();
            try {
                await(delayed.release, "account switch before dispatch");
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IOException(error);
            }
            return chain.proceed(chain.request());
        });
        TestObserver<Resource<ChatMessage>> post = repository
                .sendMessage(SESSION_A, DRAFT, app.sessionManager.getSessionGeneration()).test();
        await(delayed.entered, "validated POST at network interceptor");
        activate(tokensB);
        delayed.release.countDown();

        assertSendResult(post, Resource.Status.ERROR);
        assertStoredTokens(tokensB);
        assertTrue(wireEvents.isEmpty());
        assertEquals(0, postBodyStarts.get());
        assertTrue(commits.isEmpty());
    }

    @Test
    public void g7OldGenerationAtInterceptorCannotUseNewAccountCredentials() throws Exception {
        server = new Loopback(Fault.NONE);
        long oldGeneration = app.sessionManager.getSessionGeneration();
        activate(tokensB);
        TestObserver<Resource<ChatMessage>> post = directRepository(false)
                .sendMessage(SESSION_A, DRAFT, oldGeneration).test();

        assertSendResult(post, Resource.Status.ERROR);
        assertStoredTokens(tokensB);
        assertTrue(wireEvents.isEmpty());
        assertTrue(commits.isEmpty());
    }

    @Test
    public void g8Unexpected401KeepsDraftAndDoesNotReplayValidatedPost() throws Exception {
        openChat(Fault.EXPIRED_POST);
        openFirstSession();
        submit();

        assertTrue(awaitState(s -> status(s) == Resource.Status.ERROR).visibleMessages().isEmpty());
        scenario.onActivity(activity -> {
            assertTrue(DRAFT.contentEquals(draft(activity).getText()));
            assertTrue(activity.findViewById(R.id.btnSendMessage).isEnabled());
        });
        assertEquals(List.of("POST", "refresh"), wireEvents);
        assertEquals(List.of(1), sentAs);
        assertTrue(commits.isEmpty());
    }

    @Test
    public void g9LostAcknowledgmentAfterPreSendRefreshRemainsUnconfirmed() throws Exception {
        activateAWithExpiry(EXPIRED_TOKEN);
        loseFirstAcknowledgment();

        assertUnconfirmedComposer();
        assertEquals(List.of("refresh", "POST"), wireEvents);
        assertEquals(List.of(REFRESHED_A), sentAs);
        assertEquals(List.of(1001), commits);
    }

    private void activateAWithExpiry(String expiresAt) {
        activate(new TokenData(tokensA.getAccessToken(), tokensA.getRefreshToken(),
                expiresAt, tokensA.getRefreshTokenExpiresAt()));
    }

    private void assertRefreshWithoutPost() {
        assertEquals(List.of("refresh"), wireEvents);
        assertEquals(0, postBodyStarts.get());
        assertTrue(sentAs.isEmpty());
        assertTrue(commits.isEmpty());
    }

    private static void assertSendResult(TestObserver<Resource<ChatMessage>> post, Resource.Status status) {
        post.awaitDone(WAIT_SECONDS, TimeUnit.SECONDS).assertComplete().assertNoErrors()
                .assertValue(result -> result.getStatus() == status);
    }

    @Test
    public void f2Early401RefreshesButDoesNotReplayEvenBeforeBodyTransmission() throws Exception {
        server = new Loopback(Fault.EARLY_401);
        Resource<ChatMessage> result = sendDirect(directRepository(true));

        assertEquals(Resource.Status.ERROR, result.getStatus());
        assertEquals("Expected a definitive send rejection", "Không thể gửi tin nhắn.", result.getMessage());
        assertEquals(List.of(1), sentAs);
        assertEquals(0, postBodyStarts.get());
        assertEquals(0, postBodiesRead.get());
        assertEquals(1, refreshRequests.get());
        assertEquals(1, authRetryOffers.get());
        assertStoredTokens(rotatedA);
        assertTrue(commits.isEmpty());
    }

    @Test
    public void f3UiKeepsRejectedDraftUntilAnExplicitSendWithRefreshedCredentials() throws Exception {
        openChat(Fault.EXPIRED_POST);
        openFirstSession();
        long generation = app.sessionManager.getSessionGeneration();
        submit();

        ChatViewModel.State rejected = awaitState(s -> status(s) == Resource.Status.ERROR);
        assertTrue("Refresh must not acknowledge the original POST", rejected.visibleMessages().isEmpty());
        assertTrue(app.sessionManager.isCurrentSession(generation));
        assertStoredTokens(rotatedA);
        assertEquals(1, refreshRequests.get());
        assertEquals(List.of(1), sentAs);
        assertEquals(1, postBodiesRead.get());
        assertTrue(commits.isEmpty());
        scenario.onActivity(activity -> {
            assertTrue("Rejected draft was lost", DRAFT.contentEquals(draft(activity).getText()));
            assertTrue("User cannot explicitly send again after rejection",
                    activity.findViewById(R.id.btnSendMessage).isEnabled());
            assertFalse(activity.findViewById(R.id.chatSendRecovery).isShown());
        });

        tap(R.id.btnSendMessage);
        assertEquals(List.of(1001), messageIds(awaitState(s -> status(s) == Resource.Status.SUCCESS)));
        assertEquals(List.of(1, REFRESHED_A), sentAs);
        assertEquals(2, postBodiesRead.get());
        assertEquals(1, refreshRequests.get());
        assertEquals(List.of(1001), commits);
    }

    @Test
    public void f4Refresh401ExpiresOnlyTheCurrentSession() throws Exception {
        rejectRefresh = true;
        server = new Loopback(Fault.EXPIRED_POST);
        Resource<ChatMessage> result = sendDirect(directRepository(false));

        assertEquals(Resource.Status.ERROR, result.getStatus());
        assertEquals(List.of(1), sentAs);
        assertEquals(1, postBodiesRead.get());
        assertEquals(1, refreshRequests.get());
        assertEquals(0, authRetryOffers.get());
        assertTrue(app.sessionManager.isSessionExpired());
        assertTrue("Rejected refresh left stored credentials",
                app.tokenManager.getTokenData().onErrorComplete().isEmpty().blockingGet());
        assertTrue(commits.isEmpty());
    }

    @Test
    public void f6AccountSwitchRejectsLateSuccessfulRefresh() throws Exception {
        assertAccountSwitchDuringRefresh(false);
    }

    @Test
    public void f6AccountSwitchRejectsLateRefresh401() throws Exception {
        assertAccountSwitchDuringRefresh(true);
    }

    @Test
    public void f7SocketClosesAfterHeadersButBeforeBodyTransmission() throws Exception {
        server = new Loopback(Fault.DROP_BEFORE_BODY);
        Resource<ChatMessage> result = sendDirect(directRepository(true));

        assertEquals(Resource.Status.ERROR, result.getStatus());
        assertEquals("Lỗi kết nối máy chủ.", result.getMessage());
        assertEquals(List.of(1), sentAs);
        assertEquals(0, postBodyStarts.get());
        assertEquals(0, postBodiesRead.get());
        assertEquals(0, refreshRequests.get());
        assertTrue(commits.isEmpty());
    }

    @Test
    public void f8SocketClosesAfterBodyStartsAndOutcomeRemainsUnconfirmed() throws Exception {
        openChat(Fault.DROP_AFTER_BODY_START);
        openFirstSession();
        submit();

        awaitState(s -> status(s) == Resource.Status.UNCONFIRMED);
        assertUnconfirmedComposer();
        assertEquals(List.of(1), sentAs);
        assertEquals(1, postBodiesRead.get());
        assertEquals(0, refreshRequests.get());
        assertTrue("Fixture must stop before processing the body", commits.isEmpty());
    }

    private void assertAccountSwitchDuringRefresh(boolean rejected) throws Exception {
        rejectRefresh = rejected;
        pauseRefresh = true;
        server = new Loopback(Fault.EXPIRED_POST);
        TestObserver<Resource<ChatMessage>> post = directRepository(false)
                .sendMessage(SESSION_A, DRAFT, app.sessionManager.getSessionGeneration()).test();
        await(delayed.entered, "account A refresh reached loopback");
        activate(tokensB);
        long generation = app.sessionManager.getSessionGeneration();
        delayed.release.countDown();

        post.awaitDone(WAIT_SECONDS, TimeUnit.SECONDS).assertComplete().assertNoErrors()
                .assertValue(result -> result.getStatus() == Resource.Status.ERROR);
        assertTrue(app.sessionManager.isCurrentSession(generation));
        assertStoredTokens(tokensB);
        assertEquals(List.of(1), sentAs);
        assertEquals(1, postBodiesRead.get());
        assertEquals(1, refreshRequests.get());
        assertEquals(0, authRetryOffers.get());
        assertTrue(commits.isEmpty());
    }

    private Resource<ChatMessage> sendDirect(ChatRepositoryImpl repository) {
        return repository.sendMessage(SESSION_A, DRAFT, app.sessionManager.getSessionGeneration())
                .timeout(WAIT_SECONDS, TimeUnit.SECONDS).blockingGet();
    }

    private ChatRepositoryImpl directRepository(boolean expectContinue) {
        return directRepository(expectContinue, chain -> chain.proceed(chain.request()),
                chain -> chain.proceed(chain.request()));
    }

    private ChatRepositoryImpl directRepository(
            boolean expectContinue, Interceptor beforeAuth, Interceptor beforeNetworkGuard) {
        // The normal Debug client does not send Expect. Test it here to isolate a
        // real header-only response or disconnect without altering production.
        OkHttpClient refreshClient = new OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build();
        RefreshAuthApi refresh = loopbackRetrofit(refreshClient).create(RefreshAuthApi.class);
        TokenAuthenticator authenticator = new TokenAuthenticator(app.tokenManager, refresh, app.sessionManager);
        AuthInterceptor auth = new AuthInterceptor(app.tokenManager, app.sessionManager, authenticator);
        OkHttpClient client = new OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
                .addInterceptor(beforeAuth)
                .addInterceptor(auth)
                .authenticator((route, response) -> {
                    Request retry = authenticator.authenticate(route, response);
                    if (retry != null) {
                        authRetryOffers.incrementAndGet();
                    }
                    return retry;
                })
                .addNetworkInterceptor(beforeNetworkGuard)
                .addNetworkInterceptor(auth::guardSession)
                .addInterceptor(chain -> chain.proceed(expectContinue
                        ? chain.request().newBuilder().header("Expect", "100-continue").build() : chain.request()))
                .eventListener(new EventListener() {
                    @Override
                    public void requestBodyStart(Call call) {
                        postBodyStarts.incrementAndGet();
                    }
                })
                .build();
        return new ChatRepositoryImpl(loopbackRetrofit(client).create(ChatApi.class), new ChatMapper());
    }

    private static Retrofit loopbackRetrofit(OkHttpClient client) {
        return new Retrofit.Builder().baseUrl("http://127.0.0.1:5080/")
                .client(client).addConverterFactory(GsonConverterFactory.create()).build();
    }

    private void assertStoredTokens(TokenData expected) {
        TokenData stored = app.tokenManager.getTokenData().blockingGet();
        assertTrue("Stored access credential belongs to the wrong session",
                expected.getAccessToken().equals(stored.getAccessToken()));
        assertTrue("Stored refresh credential belongs to the wrong session",
                expected.getRefreshToken().equals(stored.getRefreshToken()));
    }

    @Test
    public void n1ConnectionUnavailableBeforePostLeavesNoCommitAndShowsError() throws Exception {
        openChat(Fault.NONE);
        openFirstSession();
        server.stopListening();

        submit();
        ChatViewModel.State state = awaitState(s -> status(s) == Resource.Status.ERROR);

        assertFalse(state.sendInFlight());
        assertEquals(0, sentAs.size());
        assertEquals(0, commits.size());
        scenario.onActivity(activity -> {
            assertTrue("Expected a send error visible on screen", text(activity, R.id.chatSendStatus).isShown());
            assertTrue("Expected draft retained", DRAFT.contentEquals(draft(activity).getText()));
        });
    }

    @Test
    public void n2LostAcknowledgmentDoesNotAutomaticallyReplayPost() throws Exception {
        loseFirstAcknowledgment();

        assertEquals("POST was automatically replayed after the response was lost", List.of(1), sentAs);
        assertEquals(List.of(1001), commits);
    }

    @Test
    public void n2LostAcknowledgmentShowsAnUncertainOutcome() throws Exception {
        loseFirstAcknowledgment();
        scenario.onActivity(activity -> {
            TextView reason = text(activity, R.id.chatSendStatus);
            assertTrue("Expected the uncertainty message",
                    reason.isShown() && activity.getString(R.string.chat_send_unconfirmed).contentEquals(reason.getText()));
        });
        tap(R.id.chatReloadAfterSend);
        awaitState(s -> messageIds(s).equals(List.of(1001)));
        assertUnconfirmedComposer();
    }

    @Test
    public void n3RetryAfterLostAcknowledgmentDoesNotPersistADuplicate() throws Exception {
        loseFirstAcknowledgment();
        assertUnconfirmedComposer();
        tap(R.id.btnSendMessage);
        tap(R.id.btnSendMessage);

        assertEquals("One draft must not create two committed message IDs after an uncertain result",
                List.of(1001), commits);
        assertEquals(List.of(1), sentAs);
    }

    @Test
    public void historyWithoutMatchingCandidateKeepsTheOutcomeUnconfirmed() throws Exception {
        historyAfterLoss = HistoryAfterLoss.EMPTY;
        loseFirstAcknowledgment();

        tap(R.id.chatReloadAfterSend);
        awaitState(s -> requestedMessagePages.size() == 2 && s.messages().status() == ChatPageState.Status.EMPTY);

        assertUnconfirmedComposer();
        assertEquals(List.of(1, 1), requestedMessagePages);
        assertEquals(List.of(1), sentAs);
    }

    @Test
    public void failedHistoryReloadLeavesDraftLockedAndAllowsAnotherRead() throws Exception {
        historyAfterLoss = HistoryAfterLoss.CONNECTION_LOST;
        loseFirstAcknowledgment();

        tap(R.id.chatReloadAfterSend);
        awaitState(s -> s.messages().status() == ChatPageState.Status.ERROR);

        assertUnconfirmedComposer();
        scenario.onActivity(activity -> assertTrue(activity.findViewById(R.id.chatReloadAfterSend).isEnabled()));
        assertEquals(List.of(1), sentAs);
    }

    @Test
    public void unresolvedDraftSurvivesRecreationAndCanBeDiscardedWithoutPosting() throws Exception {
        loseFirstAcknowledgment();
        scenario.recreate();

        assertUnconfirmedComposer();
        tap(R.id.btnSendMessage);
        tap(R.id.chatDiscardUnconfirmedDraft);
        scenario.onActivity(activity -> {
            assertTrue(draft(activity).isEnabled());
            assertEquals(0, draft(activity).getText().length());
            assertFalse(activity.findViewById(R.id.chatSendRecovery).isShown());
        });
        assertEquals(List.of(1), sentAs);
        assertEquals(List.of(1001), commits);
    }

    @Test
    public void n4OlderPageFailureRetainsNewestRowsAndRetryPreservesAnchor() throws Exception {
        openChat(Fault.PAGE_TWO);
        selectSession(0);
        awaitState(s -> s.messages().page() == 3 && s.visibleMessages().size() == 25);
        assertEquals(sequence(61, 85), messageIds(currentState()));
        awaitUi(activity -> list(activity, R.id.chatMessages).canScrollVertically(-1));

        scroll(R.id.chatMessages, -30_000);
        ChatViewModel.State failed = awaitState(s -> s.messages().status() == ChatPageState.Status.ERROR);
        assertEquals(sequence(61, 85), messageIds(failed));
        assertEquals(3, failed.messages().page());
        awaitUi(activity -> !list(activity, R.id.chatMessages).isLayoutRequested()
                && layout(activity, R.id.chatMessages).findFirstVisibleItemPosition() == 0);
        scroll(R.id.chatMessages, 24);
        AtomicInteger before = new AtomicInteger();
        scenario.onActivity(activity -> {
            RecyclerView messages = activity.findViewById(R.id.chatMessages);
            assertEquals(25, messages.getAdapter().getItemCount());
            assertEquals(activity.getString(R.string.chat_retry), text(activity, R.id.chatMoreMessages).getText());
            before.set(layout(activity, R.id.chatMessages).findViewByPosition(0).getTop());
            assertTrue("Expected a partially visible anchor", before.get() < 0);
        });

        tap(R.id.chatMoreMessages);
        ChatViewModel.State recovered = awaitState(s -> s.messages().page() == 2);
        assertEquals(sequence(31, 85), messageIds(recovered));
        awaitUi(activity -> layout(activity, R.id.chatMessages).findFirstVisibleItemPosition() == 30);
        scenario.onActivity(activity -> assertEquals(before.get(),
                layout(activity, R.id.chatMessages).findViewByPosition(30).getTop()));
        scroll(R.id.chatMessages, -30_000);
        scroll(R.id.chatMessages, -30_000);
        assertEquals(sequence(1, 85), messageIds(awaitState(s -> s.messages().page() == 1)));
        assertEquals(List.of(1, 3, 2, 2), requestedMessagePages);
    }

    @Test
    public void shortNewestPageFillsViewportFromCachedFirstPage() throws Exception {
        openChat(Fault.SHORT_TAIL);
        selectSession(0);
        ChatViewModel.State full = awaitState(s -> s.visibleMessages().size() == 31);
        assertEquals(sequence(1, 31), messageIds(full));
        assertFalse(full.canLoadOlderMessages());
        assertEquals(List.of(1, 2), requestedMessagePages);
    }

    @Test
    public void n5LateGetCannotAppearInNewlySelectedSession() throws Exception {
        openChat(Fault.DELAYED_GET);
        watchStates();
        selectSession(0);
        await(delayed.entered, "first session GET");

        selectSession(1);
        awaitState(s -> Integer.valueOf(OTHER_SESSION_A).equals(s.openSessionId())
                && messageIds(s).equals(List.of(902)));
        delayed.release.countDown();
        await(delayed.finished, "late response write or cancellation");
        scenario.onActivity(activity -> {
            assertTrue("Old session message appeared under the new selection", observed.stream()
                    .filter(s -> Integer.valueOf(OTHER_SESSION_A).equals(s.openSessionId()))
                    .noneMatch(s -> messageIds(s).contains(901)));
            assertEquals(List.of(902), messageIds(model(activity).getState().getValue()));
        });
    }

    @Test
    public void n6OffsetOverlapShowsReloadAndRecoversAfterOrderingStabilizes() throws Exception {
        openChat(Fault.MOVING_OFFSET);
        assertEquals(sequence(1, 20), sessionIds(currentState()));

        openHistory();
        scroll(R.id.chatSessions, 30_000);
        ChatViewModel.State inconsistent = awaitState(s -> s.sessions().status() == ChatPageState.Status.RELOAD_REQUIRED);
        assertEquals(sequence(1, 20), sessionIds(inconsistent));
        assertEquals(1, inconsistent.sessions().page());
        assertFalse(inconsistent.sessions().hasMore());
        assertEquals(List.of(1, 2), requestedSessionPages);
        scenario.onActivity(activity -> {
            assertEquals(activity.getString(R.string.chat_sessions_reload_required),
                    text(activity, R.id.chatSessionStatus).getText());
            assertEquals(activity.getString(R.string.chat_reload_sessions),
                    text(activity, R.id.chatMoreSessions).getText());
            assertEquals(20, list(activity, R.id.chatSessions).getAdapter().getItemCount());
        });

        tap(R.id.chatMoreSessions);
        awaitState(s -> s.sessions().status() == ChatPageState.Status.SUCCESS && sessionIds(s).get(0) == 21);
        awaitUi(activity -> !list(activity, R.id.chatSessions).isLayoutRequested());
        scroll(R.id.chatSessions, -30_000);
        scroll(R.id.chatSessions, 30_000);
        ChatViewModel.State finalPage = awaitState(s -> s.sessions().page() == 2);
        List<Integer> ids = sessionIds(finalPage);
        List<Integer> expected = sequence(1, 20);
        expected.add(0, 21);
        assertEquals(expected, ids);
        assertEquals(List.of(1, 2, 1, 2), requestedSessionPages);
        assertEquals(21, finalPage.sessions().totalItems());
        assertFalse(finalPage.sessions().hasMore());
    }

    @Test
    public void sessionPageTwoNetworkFailureRetainsFirstPageAndRetriesPageTwo() throws Exception {
        openChat(Fault.SESSION_PAGE_TWO);
        openHistory();
        scroll(R.id.chatSessions, 30_000);
        scroll(R.id.chatSessions, 30_000);
        ChatViewModel.State failed = awaitState(s -> s.sessions().status() == ChatPageState.Status.ERROR);
        assertEquals(sequence(1, 20), sessionIds(failed));
        assertEquals(1, failed.sessions().page());
        scenario.onActivity(activity -> assertEquals(activity.getString(R.string.chat_retry),
                text(activity, R.id.chatMoreSessions).getText()));

        tap(R.id.chatMoreSessions);
        assertEquals(sequence(1, 21), sessionIds(awaitState(s -> s.sessions().page() == 2)));
        assertEquals(List.of(1, 2, 2), requestedSessionPages);
    }

    @Test
    public void drawerSearchSelectionAndRecreateKeepTheDraftAndCloseOnBack() throws Exception {
        openChat(Fault.NONE);
        selectSession(0);
        awaitState(s -> s.messages().status() == ChatPageState.Status.EMPTY);
        scenario.onActivity(activity -> draft(activity).setText(DRAFT));
        openHistory();
        scenario.onActivity(activity -> ((EditText) activity.findViewById(R.id.chatSearchHistory)).setText("102"));
        awaitUi(activity -> list(activity, R.id.chatSessions).getAdapter().getItemCount() == 1);
        scenario.recreate();
        awaitUi(activity -> historyOpen(activity) && list(activity, R.id.chatSessions).getAdapter().getItemCount() == 1);
        scenario.onActivity(activity -> {
            assertEquals("102", text(activity, R.id.chatSearchHistory).getText().toString());
            activity.getOnBackPressedDispatcher().onBackPressed();
        });
        awaitUi(activity -> !historyVisible(activity));
        scenario.onActivity(activity -> {
            assertEquals(DRAFT, draft(activity).getText().toString());
            assertTrue(activity.findViewById(R.id.bottom_bar).isShown());
            assertEquals(View.GONE, activity.findViewById(R.id.fabAdd).getVisibility());
        });
        selectSession(0);
        awaitState(s -> Integer.valueOf(OTHER_SESSION_A).equals(s.openSessionId()));
        awaitUi(activity -> !historyVisible(activity));
        scenario.onActivity(activity -> assertEquals("", draft(activity).getText().toString()));
        openHistory();
        tap(R.id.chatCloseHistory);
        awaitUi(activity -> !historyVisible(activity));
    }

    @Test
    public void createFromHistoryOpensTheNewConversationWithOneRequest() throws Exception {
        openChat(Fault.NONE);
        openHistory();
        tap(R.id.chatCreateFromHistory);
        ChatViewModel.State created = awaitState(s -> Integer.valueOf(103).equals(s.openSessionId())
                && s.messages().status() == ChatPageState.Status.EMPTY);
        assertEquals(Resource.Status.SUCCESS, created.createAction().getStatus());
        awaitUi(activity -> !historyVisible(activity));
        assertEquals(1, createdSessions.get());
    }

    @Test
    public void chatComposerAndNavigationStayAboveImeInsets() throws Exception {
        openChat(Fault.NONE);
        openFirstSession();
        AtomicInteger bottomInset = new AtomicInteger();
        scenario.onActivity(activity -> {
            View root = activity.findViewById(R.id.main_root);
            WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(root);
            assertTrue(insets != null);
            int bottom = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom + 180;
            bottomInset.set(bottom);
            ViewCompat.dispatchApplyWindowInsets(root, new WindowInsetsCompat.Builder(insets)
                    .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, bottom))
                    .setVisible(WindowInsetsCompat.Type.ime(), true)
                    .build());
        });
        awaitUi(activity -> !activity.findViewById(R.id.main_root).isLayoutRequested());
        scenario.onActivity(activity -> {
            View root = activity.findViewById(R.id.main_root);
            View nav = activity.findViewById(R.id.bottom_bar);
            View composer = activity.findViewById(R.id.chatComposer);
            assertEquals(bottomInset.get(), root.getPaddingBottom());
            assertTrue(composer.isShown());
            assertTrue(nav.isShown());
            assertTrue(windowTop(composer) + composer.getHeight() <= windowTop(nav));
            assertTrue(windowTop(nav) + nav.getHeight() <= windowTop(root) + root.getHeight() - bottomInset.get());
            assertEquals(View.GONE, activity.findViewById(R.id.fabAdd).getVisibility());
        });
    }

    private static int windowTop(View view) {
        int[] position = new int[2];
        view.getLocationInWindow(position);
        return position[1];
    }

    @Test
    public void n7RecreationWhilePostIsPendingDoesNotSendAgain() throws Exception {
        openChat(Fault.DELAYED_POST);
        openFirstSession();
        AtomicReference<ChatViewModel> previousModel = new AtomicReference<>();
        AtomicReference<View> previousComposer = new AtomicReference<>();
        scenario.onActivity(activity -> {
            previousModel.set(model(activity));
            previousComposer.set(draft(activity));
        });
        submit();
        await(delayed.entered, "commit before POST acknowledgment");

        scenario.recreate();
        scenario.onActivity(activity -> {
            assertNotSame(previousComposer.get(), draft(activity));
            assertSame(previousModel.get(), model(activity));
            assertFalse(draft(activity).isEnabled());
            assertFalse(activity.findViewById(R.id.btnSendMessage).isEnabled());
        });
        assertEquals(List.of(1), sentAs);
        delayed.release.countDown();
        assertEquals(List.of(1001), messageIds(awaitState(s -> status(s) == Resource.Status.SUCCESS)));
        assertEquals(List.of(1001), commits);
        assertEquals(List.of(1), sentAs);
    }

    @Test
    public void n8AccountChangeDiscardsOldChatAndNeverReplaysPostAsNewAccount() throws Exception {
        openChat(Fault.SWITCH_ACCOUNT);
        selectSession(0);
        awaitState(s -> messageIds(s).equals(List.of(901)));
        submit();
        await(delayed.entered, "old account POST at server");

        // Replace the session generation without navigating away, so the same fragment
        // must discard its old data and reload with the new account.
        activate(tokensB);
        awaitState(s -> sessionIds(s).equals(List.of(SESSION_B)));
        scenario.onActivity(activity -> {
            ChatViewModel.State state = model(activity).getState().getValue();
            assertTrue("Old account left a selected session", state.openSessionId() == null);
            assertTrue(state.visibleMessages().isEmpty());
            assertEquals(0, draft(activity).getText().length());
        });
        watchStates();
        selectSession(0);
        awaitState(s -> messageIds(s).equals(List.of(903)));
        delayed.release.countDown();
        await(delayed.finished, "old account 401 write or cancellation");

        scenario.onActivity(activity -> {
            assertTrue("Old Chat data returned after the account changed", observed.stream()
                    .noneMatch(s -> sessionIds(s).contains(SESSION_A) || messageIds(s).contains(901)));
            assertEquals(List.of(903), messageIds(model(activity).getState().getValue()));
        });
        assertEquals("Old POST was replayed after account switch", List.of(1), sentAs);
        assertEquals(0, refreshRequests.get());
        assertTrue(commits.isEmpty());
    }

    private void activate(TokenData tokens) {
        assertTrue(app.sessionManager.activateSession(app.sessionManager.getSessionGeneration(),
                app.tokenManager.saveTokenData(tokens)));
    }

    private void openChat(Fault fault) throws Exception {
        server = new Loopback(fault);
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(activity -> {
            activity.findViewById(R.id.navChatbot).performClick();
            activity.getSupportFragmentManager().executePendingTransactions();
        });
        awaitState(s -> s.sessions().status() == ChatPageState.Status.SUCCESS);
    }

    private void openFirstSession() throws Exception {
        selectSession(0);
        awaitState(s -> s.messages().status() == ChatPageState.Status.EMPTY);
    }

    private void loseFirstAcknowledgment() throws Exception {
        openChat(Fault.LOST_ACK);
        openFirstSession();
        submit();
        ChatViewModel.State settled = awaitState(s -> status(s) != Resource.Status.LOADING);
        assertEquals("Expected one committed message without a client acknowledgment", List.of(1001), commits);
        assertEquals("Expected an unconfirmed send after the response was lost", Resource.Status.UNCONFIRMED,
                status(settled));
        assertTrue("Unacknowledged message appeared locally", settled.visibleMessages().isEmpty());
    }

    private void assertUnconfirmedComposer() {
        scenario.onActivity(activity -> {
            assertTrue("Recovery actions must be visible", activity.findViewById(R.id.chatSendRecovery).isShown());
            assertTrue("An unconfirmed draft must be preserved", DRAFT.contentEquals(draft(activity).getText()));
            assertFalse(draft(activity).isEnabled());
            assertFalse(activity.findViewById(R.id.btnSendMessage).isEnabled());
            assertEquals(Resource.Status.UNCONFIRMED, status(model(activity).getState().getValue()));
        });
    }

    private void selectSession(int position) throws Exception {
        openHistory();
        awaitUi(activity -> list(activity, R.id.chatSessions).findViewHolderForAdapterPosition(position) != null);
        scenario.onActivity(activity -> {
            RecyclerView sessions = list(activity, R.id.chatSessions);
            assertTrue(sessions.findViewHolderForAdapterPosition(position).itemView.performClick());
        });
    }

    private void openHistory() throws Exception {
        scenario.onActivity(activity -> {
            if (!historyOpen(activity)) {
                activity.findViewById(R.id.chatOpenHistory).performClick();
            }
        });
        awaitUi(ChatNetworkRegressionTest::historyOpen);
    }

    private static boolean historyOpen(MainActivity activity) {
        DrawerLayout drawer = activity.findViewById(R.id.chatDrawer);
        return drawer.isDrawerOpen(activity.findViewById(R.id.chatHistoryPanel));
    }

    private static boolean historyVisible(MainActivity activity) {
        DrawerLayout drawer = activity.findViewById(R.id.chatDrawer);
        return drawer.isDrawerVisible(activity.findViewById(R.id.chatHistoryPanel));
    }

    private void awaitUi(Predicate<MainActivity> condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        AtomicBoolean matched = new AtomicBoolean();
        do {
            scenario.onActivity(activity -> matched.set(condition.test(activity)));
            if (matched.get()) {
                return;
            }
            Thread.sleep(25);
        } while (System.nanoTime() < deadline);
        assertTrue("Timed out waiting for laid-out Chat UI", matched.get());
    }

    private static RecyclerView list(MainActivity activity, int id) {
        return activity.findViewById(id);
    }

    private static LinearLayoutManager layout(MainActivity activity, int id) {
        return (LinearLayoutManager) list(activity, id).getLayoutManager();
    }

    private void scroll(int id, int dy) {
        scenario.onActivity(activity -> list(activity, id).scrollBy(0, dy));
    }

    private void submit() {
        scenario.onActivity(activity -> {
            draft(activity).setText(DRAFT);
            View send = activity.findViewById(R.id.btnSendMessage);
            assertTrue("Expected an enabled composer", send.isEnabled());
            send.performClick();
        });
    }

    private void tap(int id) {
        scenario.onActivity(activity -> activity.findViewById(id).performClick());
    }

    private static EditText draft(MainActivity activity) {
        return activity.findViewById(R.id.etChatMessage);
    }

    private static TextView text(MainActivity activity, int id) {
        return activity.findViewById(id);
    }

    private static ChatViewModel model(MainActivity activity) {
        Fragment chat = activity.getSupportFragmentManager().findFragmentByTag("chatbot");
        return new ViewModelProvider(chat).get(ChatViewModel.class);
    }

    private ChatViewModel.State currentState() {
        AtomicReference<ChatViewModel.State> state = new AtomicReference<>();
        scenario.onActivity(activity -> state.set(model(activity).getState().getValue()));
        return state.get();
    }

    private void watchStates() {
        scenario.onActivity(activity -> model(activity).getState().observe(activity, observed::add));
    }

    private ChatViewModel.State awaitState(Predicate<ChatViewModel.State> matches) throws Exception {
        AtomicReference<LiveData<ChatViewModel.State>> live = new AtomicReference<>();
        AtomicReference<ChatViewModel.State> match = new AtomicReference<>();
        CountDownLatch ready = new CountDownLatch(1);
        Observer<ChatViewModel.State> observer = state -> {
            if (matches.test(state) && match.compareAndSet(null, state)) {
                ready.countDown();
            }
        };
        scenario.onActivity(activity -> {
            live.set(model(activity).getState());
            live.get().observeForever(observer);
        });
        try {
            await(ready, "expected Chat state");
            return match.get();
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> live.get().removeObserver(observer));
        }
    }

    private static Resource.Status status(ChatViewModel.State state) {
        return state.sendAction().getStatus();
    }

    private static List<Integer> messageIds(ChatViewModel.State state) {
        return state.visibleMessages().stream().map(ChatMessage::getId).collect(Collectors.toList());
    }

    private static List<Integer> sessionIds(ChatViewModel.State state) {
        return state.sessions().items().stream().map(ChatSession::getId).collect(Collectors.toList());
    }

    private static List<Integer> sequence(int first, int last) {
        return IntStream.rangeClosed(first, last).boxed().collect(Collectors.toList());
    }

    private static void await(CountDownLatch latch, String event) throws InterruptedException {
        assertTrue("Timed out waiting for " + event, latch.await(WAIT_SECONDS, TimeUnit.SECONDS));
    }

    private static TokenData syntheticTokens() {
        return new TokenData(UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                VALID_TOKEN_EXPIRY, VALID_TOKEN_EXPIRY);
    }

    private static final class Gate {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch finished = new CountDownLatch(1);
    }

    private final class Loopback implements AutoCloseable {
        private final Fault fault;
        private final ServerSocket listener;
        private final ExecutorService workers = Executors.newCachedThreadPool();
        private final AtomicReference<String> failure = new AtomicReference<>();
        private final AtomicInteger nextMessageId = new AtomicInteger(1000);
        private final Future<?> acceptTask;

        Loopback(Fault fault) throws IOException {
            this.fault = fault;
            listener = new ServerSocket();
            listener.setReuseAddress(true);
            listener.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 5080));
            acceptTask = workers.submit(this::accept);
        }

        private void accept() {
            try {
                while (!listener.isClosed()) {
                    Socket socket = listener.accept();
                    workers.execute(() -> respond(socket));
                }
            } catch (IOException error) {
                if (!listener.isClosed()) {
                    failure.compareAndSet(null, error.getClass().getSimpleName());
                }
            }
        }

        private void respond(Socket socket) {
            try (Socket connection = socket) {
                connection.setSoTimeout((int) TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
                BufferedSource input = Okio.buffer(Okio.source(connection));
                BufferedSink output = Okio.buffer(Okio.sink(connection));
                String requestLine = input.readUtf8Line();
                if (requestLine == null) {
                    return;
                }
                String[] request = requestLine.split(" ");
                String authorization = null;
                boolean expectContinue = false;
                int length = 0;
                for (String line = input.readUtf8LineStrict(); !line.isEmpty(); line = input.readUtf8LineStrict()) {
                    int separator = line.indexOf(':');
                    String name = line.substring(0, separator);
                    String value = line.substring(separator + 1).trim();
                    if ("Authorization".equalsIgnoreCase(name)) {
                        authorization = value;
                    } else if ("Expect".equalsIgnoreCase(name)) {
                        expectContinue = "100-continue".equalsIgnoreCase(value);
                    } else if ("Content-Length".equalsIgnoreCase(name)) {
                        length = Integer.parseInt(value);
                    }
                }
                int account = ("Bearer " + tokensA.getAccessToken()).equals(authorization) ? 1
                        : ("Bearer " + tokensB.getAccessToken()).equals(authorization) ? 2
                        : ("Bearer " + rotatedA.getAccessToken()).equals(authorization) ? REFRESHED_A : 0;
                URI target = URI.create(request[1]);
                boolean chatPost = "POST".equals(request[0]) && target.getPath().startsWith(SESSIONS + "/")
                        && target.getPath().endsWith("/messages");
                if (chatPost) {
                    wireEvents.add("POST");
                    sentAs.add(account);
                    if (fault == Fault.EARLY_401 || fault == Fault.DROP_BEFORE_BODY) {
                        assertTrue("Header-only fixture requires Expect", expectContinue);
                        if (fault == Fault.EARLY_401) {
                            write(output, "401 Unauthorized", "{}");
                        }
                        return;
                    }
                    if (fault == Fault.DROP_AFTER_BODY_START) {
                        assertTrue("Expected a nonempty POST body", length > 0);
                        input.readByte();
                        postBodiesRead.incrementAndGet();
                        return;
                    }
                }
                String body = input.readUtf8(length);
                if (chatPost) {
                    postBodiesRead.incrementAndGet();
                }
                route(output, request[0], target, account, body);
            } catch (Exception | AssertionError error) {
                failure.compareAndSet(null, error.getClass().getSimpleName());
            }
        }

        private void route(BufferedSink output, String method, URI target, int account, String body) throws Exception {
            String path = target.getPath();
            if ("/api/auth/refresh".equals(path)) {
                wireEvents.add("refresh");
                refreshRequests.incrementAndGet();
                assertTrue("Refresh did not belong to the fixture account", tokensA.getRefreshToken()
                        .equals(JsonParser.parseString(body).getAsJsonObject().get("refreshToken").getAsString()));
                if (fault == Fault.DROP_REFRESH_RESPONSE) {
                    return;
                }
                String status = rejectRefresh ? "401 Unauthorized" : "200 OK";
                String reply = rejectRefresh ? "{}" : rotatedTokensJson();
                if (pauseRefresh) {
                    delayedReply(output, status, reply);
                } else {
                    write(output, status, reply);
                }
                return;
            }
            if (!path.startsWith(SESSIONS)) {
                // Overview also loads when MainActivity starts. This test serves only Chat.
                write(output, "503 Service Unavailable", "{}");
                return;
            }
            assertTrue("Chat was called without a known synthetic account", account != 0);
            if (SESSIONS.equals(path)) {
                if ("POST".equals(method)) {
                    createdSessions.incrementAndGet();
                    write(output, "201 Created", "{\"success\":true,\"data\":" + sessionJson(103) + "}");
                } else {
                    getSessions(output, pageNumber(target), account);
                }
                return;
            }
            int session = Integer.parseInt(path.substring(SESSIONS.length() + 1, path.lastIndexOf('/')));
            if ("GET".equals(method)) {
                getMessages(output, session, pageNumber(target));
            } else {
                assertEquals("POST", method);
                assertTrue("Expected the synthetic draft in the request body",
                        DRAFT.equals(JsonParser.parseString(body).getAsJsonObject().get("content").getAsString()));
                postMessage(output, session, account);
            }
        }

        private void getSessions(BufferedSink output, int page, int account) throws IOException {
            requestedSessionPages.add(page);
            List<Integer> ids;
            int total;
            if (account == 2) {
                ids = List.of(SESSION_B);
                total = ids.size();
            } else if (fault == Fault.MOVING_OFFSET || fault == Fault.SESSION_PAGE_TWO) {
                if (fault == Fault.SESSION_PAGE_TWO && page == 2 && failedPages.getAndIncrement() == 0) {
                    return;
                }
                // The first page saw IDs 1..20. ID 21 then moves to the head,
                // so offset 20 selects the already-loaded ID 20 until page 1 is reloaded.
                ids = sequence(1, 21);
                if (fault == Fault.MOVING_OFFSET && page > 1) {
                    sessionMoved.set(true);
                }
                if (sessionMoved.get()) {
                    ids.add(0, ids.remove(ids.size() - 1));
                }
                total = ids.size();
                int offset = (page - 1) * 20;
                ids = ids.subList(offset, Math.min(offset + 20, ids.size()));
            } else {
                ids = createdSessions.get() == 0 ? List.of(SESSION_A, OTHER_SESSION_A)
                        : List.of(103, SESSION_A, OTHER_SESSION_A);
                total = ids.size();
            }
            List<String> rows = ids.stream().map(ChatNetworkRegressionTest::sessionJson).collect(Collectors.toList());
            write(output, "200 OK", pageJson(rows, page, 20, total));
        }

        private void getMessages(BufferedSink output, int session, int page) throws Exception {
            requestedMessagePages.add(page);
            if (fault == Fault.PAGE_TWO && page == 2 && failedPages.getAndIncrement() == 0) {
                return;
            }
            if (fault == Fault.LOST_ACK && !commits.isEmpty() && historyAfterLoss == HistoryAfterLoss.CONNECTION_LOST) {
                return;
            }
            List<Integer> ids = switch (fault) {
                case PAGE_TWO -> sequence((page - 1) * 30 + 1, Math.min(page * 30, 85));
                case SHORT_TAIL -> page == 1 ? sequence(1, 30) : List.of(31);
                case DELAYED_GET, SWITCH_ACCOUNT -> List.of(
                        session == SESSION_B ? 903 : session == OTHER_SESSION_A ? 902 : 901);
                case LOST_ACK -> historyAfterLoss == HistoryAfterLoss.COMMITTED ? new ArrayList<>(commits) : List.of();
                default -> Collections.emptyList();
            };
            int total = fault == Fault.PAGE_TWO ? 85 : fault == Fault.SHORT_TAIL ? 31 : ids.size();
            List<String> rows = ids.stream().map(id -> messageJson(session, id)).collect(Collectors.toList());
            String body = pageJson(rows, page, 30, total);
            if (fault == Fault.DELAYED_GET && session == SESSION_A) {
                delayedReply(output, "200 OK", body);
            } else {
                write(output, "200 OK", body);
            }
        }

        private void postMessage(BufferedSink output, int session, int account) throws Exception {
            if (fault == Fault.EXPIRED_POST && account == 1) {
                write(output, "401 Unauthorized", "{}");
                return;
            }
            if (fault == Fault.SWITCH_ACCOUNT) {
                delayedReply(output, "401 Unauthorized", "{}");
                return;
            }
            int id = nextMessageId.incrementAndGet();
            commits.add(id);
            if (fault == Fault.LOST_ACK && id == 1001) {
                return;
            }
            String body = "{\"success\":true,\"data\":" + messageJson(session, id) + "}";
            if (fault == Fault.DELAYED_POST) {
                delayedReply(output, "201 Created", body);
            } else {
                write(output, "201 Created", body);
            }
        }

        private void delayedReply(BufferedSink output, String status, String body) throws Exception {
            delayed.entered.countDown();
            try {
                await(delayed.release, "release of delayed HTTP response");
                write(output, status, body);
            } catch (SocketException ignored) {
                // Switching session or account can cancel the HTTP exchange at the client.
            } finally {
                delayed.finished.countDown();
            }
        }

        void stopListening() throws IOException {
            listener.close();
        }

        @Override
        public void close() throws Exception {
            stopListening();
            try {
                acceptTask.get(WAIT_SECONDS, TimeUnit.SECONDS);
            } finally {
                workers.shutdown();
            }
            assertTrue("Loopback workers did not stop", workers.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS));
            assertTrue("Unexpected loopback error: " + failure.get(), failure.get() == null);
        }
    }

    private static void write(BufferedSink output, String status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        output.writeUtf8("HTTP/1.1 " + status + "\r\nContent-Type: application/json\r\nContent-Length: "
                + bytes.length + "\r\nConnection: close\r\n\r\n");
        output.write(bytes).flush();
    }

    private static String sessionJson(int id) {
        return "{\"id\":" + id + ",\"title\":\"Fixture session " + id
                + "\",\"createdAt\":\"" + TIME + "\",\"updatedAt\":\"" + TIME + "\"}";
    }

    private static String messageJson(int session, int id) {
        return "{\"id\":" + id + ",\"chatSessionId\":" + session
                + ",\"role\":\"user\",\"content\":\"" + DRAFT + "\",\"createdAt\":\"" + TIME + "\"}";
    }

    private String rotatedTokensJson() {
        return "{\"accessToken\":\"" + rotatedA.getAccessToken() + "\",\"refreshToken\":\""
                + rotatedA.getRefreshToken() + "\",\"accessTokenExpiresAt\":\"" + rotatedA.getAccessTokenExpiresAt()
                + "\",\"refreshTokenExpiresAt\":\"" + rotatedA.getRefreshTokenExpiresAt() + "\"}";
    }

    private static String pageJson(List<String> rows, int page, int size, int total) {
        return "{\"success\":true,\"data\":{\"items\":[" + String.join(",", rows) + "],\"page\":"
                + page + ",\"pageSize\":" + size + ",\"totalItems\":" + total
                + ",\"totalPages\":" + ((total + size - 1) / size) + "}}";
    }

    private static int pageNumber(URI target) {
        for (String field : target.getQuery().split("&")) {
            if (field.startsWith("page=")) {
                return Integer.parseInt(field.substring("page=".length()));
            }
        }
        throw new AssertionError("Expected an explicit Chat page");
    }
}
