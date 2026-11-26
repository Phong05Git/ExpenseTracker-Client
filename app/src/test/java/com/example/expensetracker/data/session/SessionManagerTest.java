package com.example.expensetracker.data.session;

import com.example.expensetracker.domain.model.TokenData;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.subjects.CompletableSubject;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class SessionManagerTest {
    private static final int WAIT_SECONDS = 5;
    private final SessionManager sessions = new SessionManager();

    @Test
    public void interruptedRefreshWriteFinishesBeforeReplacementSessionCanWrite() throws Exception {
        sessions.reset();
        long generationA = sessions.getSessionGeneration();
        AtomicReference<String> stored = new AtomicReference<>("initial A");
        CountDownLatch writingA = new CountDownLatch(1);
        CompletableSubject resumeWrite = CompletableSubject.create();
        FutureTask<Boolean> refresh = new FutureTask<>(() -> sessions.updateCredentials(generationA,
                resumeWrite.doOnSubscribe(ignored -> writingA.countDown())
                        .andThen(Completable.fromAction(() -> stored.set("refreshed A")))));
        Thread refreshThread = launch(refresh);
        FutureTask<Boolean> login = new FutureTask<>(() -> sessions.activateSession(generationA,
                Completable.fromAction(() -> stored.set("account B"))));

        try {
            assertTrue(writingA.await(WAIT_SECONDS, TimeUnit.SECONDS));
            refreshThread.interrupt();
            assertBlocked(launch(login), login);
        } finally {
            resumeWrite.onComplete();
        }

        assertTrue(refresh.get(WAIT_SECONDS, TimeUnit.SECONDS));
        assertTrue(login.get(WAIT_SECONDS, TimeUnit.SECONDS));
        assertEquals("account B", stored.get());
        assertFalse(sessions.updateCredentials(generationA, unexpectedMutation()));
    }

    @Test
    public void expirationAndReplacementCannotInterleaveAcrossCredentialClear() throws Exception {
        sessions.reset();
        long generationA = sessions.getSessionGeneration();
        AtomicReference<String> stored = new AtomicReference<>("account A");
        CountDownLatch clearingA = new CountDownLatch(1);
        CompletableSubject resumeClear = CompletableSubject.create();
        FutureTask<Boolean> expire = new FutureTask<>(() -> sessions.expireSession(generationA,
                resumeClear.doOnSubscribe(ignored -> clearingA.countDown())
                        .andThen(Completable.fromAction(() -> stored.set(null)))));
        launch(expire);
        FutureTask<Boolean> login = new FutureTask<>(() -> sessions.activateSession(sessions.getSessionGeneration(),
                Completable.fromAction(() -> stored.set("account B"))));

        try {
            assertTrue(clearingA.await(WAIT_SECONDS, TimeUnit.SECONDS));
            assertBlocked(launch(login), login);
        } finally {
            resumeClear.onComplete();
        }

        assertTrue(expire.get(WAIT_SECONDS, TimeUnit.SECONDS));
        assertTrue(login.get(WAIT_SECONDS, TimeUnit.SECONDS));
        assertFalse(sessions.expireSession(generationA, unexpectedMutation()));
        assertTrue(sessions.isSessionActive());
        assertEquals("account B", stored.get());
    }

    @Test
    public void requestSnapshotWaitsUntilLoginPublishesItsGeneration() throws Exception {
        sessions.reset();
        long generationA = sessions.getSessionGeneration();
        TokenData previous = new TokenData(null, null, null, null);
        TokenData replacement = new TokenData(null, null, null, null);
        AtomicReference<TokenData> stored = new AtomicReference<>(previous);
        CountDownLatch writingB = new CountDownLatch(1);
        CompletableSubject finishLogin = CompletableSubject.create();
        FutureTask<Boolean> login = new FutureTask<>(() -> sessions.activateSession(generationA,
                Completable.fromAction(() -> {
                    stored.set(replacement);
                    writingB.countDown();
                }).andThen(finishLogin)));
        launch(login);
        FutureTask<SessionManager.Credentials> request = new FutureTask<>(
                () -> sessions.readCredentials(Single.fromCallable(stored::get)));

        try {
            assertTrue(writingB.await(WAIT_SECONDS, TimeUnit.SECONDS));
            assertBlocked(launch(request), request);
        } finally {
            finishLogin.onComplete();
        }

        assertTrue(login.get(WAIT_SECONDS, TimeUnit.SECONDS));
        SessionManager.Credentials current = request.get(WAIT_SECONDS, TimeUnit.SECONDS);
        assertTrue(current.tokens() == replacement);
        assertTrue(sessions.isCurrentSession(current.generation()));
        assertFalse(sessions.isCurrentSession(generationA));
        assertNull(sessions.readCredentials(generationA, Single.just(replacement)));
    }

    private static Completable unexpectedMutation() {
        return Completable.fromAction(() -> {
            throw new AssertionError("A stale session started a storage mutation");
        });
    }

    private static Thread launch(FutureTask<?> task) {
        Thread thread = new Thread(task);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static void assertBlocked(Thread worker, FutureTask<?> task) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (!task.isDone() && worker.getState() != Thread.State.BLOCKED && System.nanoTime() < deadline) {
            Thread.yield();
        }
        assertEquals("Concurrent operation did not wait for the storage mutation",
                Thread.State.BLOCKED, worker.getState());
    }
}
