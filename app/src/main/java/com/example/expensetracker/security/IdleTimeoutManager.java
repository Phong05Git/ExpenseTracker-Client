package com.example.expensetracker.security;

import android.os.Handler;
import android.os.Looper;

import com.example.expensetracker.data.prefs.TokenManager;
import com.example.expensetracker.data.session.SessionManager;

import javax.inject.Inject;
import javax.inject.Singleton;

@Singleton
public final class IdleTimeoutManager {
    private static final long IDLE_TIMEOUT_MILLIS = 15 * 60 * 1000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final TokenManager tokenManager;
    private final SessionManager sessionManager;
    private Runnable timeoutRunnable;

    private boolean monitoring;

    @Inject
    public IdleTimeoutManager(
            TokenManager tokenManager,
            SessionManager sessionManager) {
        this.tokenManager = tokenManager;
        this.sessionManager = sessionManager;
    }

    public synchronized void start() {
        monitoring = true;
        reset();
    }

    public synchronized void stop() {
        monitoring = false;
        cancelTimeout();
    }

    public synchronized void reset() {
        if (!monitoring) {
            return;
        }

        cancelTimeout();
        long generation = sessionManager.getSessionGeneration();
        timeoutRunnable = new Runnable() {
            @Override
            public void run() {
                expireAfterIdle(this, generation);
            }
        };
        handler.postDelayed(timeoutRunnable, IDLE_TIMEOUT_MILLIS);
    }

    private synchronized void expireAfterIdle(Runnable timeout, long generation) {
        if (timeoutRunnable != timeout) {
            return;
        }
        monitoring = false;
        timeoutRunnable = null;
        new Thread(() -> {
            try {
                sessionManager.expireSession(generation, tokenManager.clear());
            } catch (RuntimeException ignored) {
            }
        }).start();
    }

    private void cancelTimeout() {
        if (timeoutRunnable != null) {
            handler.removeCallbacks(timeoutRunnable);
            timeoutRunnable = null;
        }
    }
}
