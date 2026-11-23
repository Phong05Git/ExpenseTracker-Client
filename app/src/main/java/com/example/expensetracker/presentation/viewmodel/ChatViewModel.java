package com.example.expensetracker.presentation.viewmodel;

import androidx.annotation.MainThread;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.example.expensetracker.data.session.SessionManager;
import com.example.expensetracker.domain.common.Resource;
import com.example.expensetracker.domain.model.ChatMessage;
import com.example.expensetracker.domain.model.ChatSession;
import com.example.expensetracker.domain.usecase.chat.CreateChatSessionUseCase;
import com.example.expensetracker.domain.usecase.chat.GetChatMessagesUseCase;
import com.example.expensetracker.domain.usecase.chat.GetChatSessionsUseCase;
import com.example.expensetracker.domain.usecase.chat.SendChatMessageUseCase;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import javax.inject.Inject;

import dagger.hilt.android.lifecycle.HiltViewModel;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Scheduler;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

@HiltViewModel
@MainThread
public class ChatViewModel extends ViewModel {
    private static final int SESSION_PAGE_SIZE = 20;
    private static final int MESSAGE_PAGE_SIZE = 30;

    private enum Operation {
        SESSION_PAGE, MESSAGE_PAGE, CREATE, SEND
    }

    public record State(
            boolean sessionActive,
            ChatPageState<ChatSession> sessions,
            @Nullable Integer openSessionId,
            ChatPageState<ChatMessage> messages,
            List<ChatMessage> visibleMessages,
            Resource<ChatSession> createAction,
            Resource<ChatMessage> sendAction,
            boolean sendInFlight) {

        public State {
            visibleMessages = Collections.unmodifiableList(new ArrayList<>(visibleMessages));
        }
    }

    private final GetChatSessionsUseCase getSessions;
    private final CreateChatSessionUseCase createSession;
    private final GetChatMessagesUseCase getMessages;
    private final SendChatMessageUseCase sendMessage;
    private final SessionManager sessionManager;
    private final Scheduler io;
    private final Scheduler main;

    private final MutableLiveData<State> state = new MutableLiveData<>();
    private final EnumMap<Operation, SerialDisposable> pending = new EnumMap<>(Operation.class);
    private final Disposable sessionChanges;

    private long generation;
    private long selection;
    private boolean cleared;
    private Integer openSessionId;
    private int requestedSessionPage;
    private int requestedMessagePage;
    private ChatPageState<ChatSession> sessions = ChatPageState.idle();
    private ChatPageState<ChatMessage> messages = ChatPageState.idle();
    private final List<ChatMessage> sentMessages = new ArrayList<>();
    private Resource<ChatSession> createAction = Resource.idle();
    private Resource<ChatMessage> sendAction = Resource.idle();

    @Inject
    public ChatViewModel(GetChatSessionsUseCase getSessions, CreateChatSessionUseCase createSession,
                         GetChatMessagesUseCase getMessages, SendChatMessageUseCase sendMessage,
                         SessionManager sessionManager) {
        this(getSessions, createSession, getMessages, sendMessage, sessionManager,
                Schedulers.io(), AndroidSchedulers.mainThread());
    }

    ChatViewModel(GetChatSessionsUseCase getSessions, CreateChatSessionUseCase createSession,
                  GetChatMessagesUseCase getMessages, SendChatMessageUseCase sendMessage,
                  SessionManager sessionManager, Scheduler io, Scheduler main) {
        this.getSessions = getSessions;
        this.createSession = createSession;
        this.getMessages = getMessages;
        this.sendMessage = sendMessage;
        this.sessionManager = sessionManager;
        this.io = io;
        this.main = main;
        generation = sessionManager.getSessionGeneration();
        publish();
        sessionChanges = sessionManager.observeSessionGeneration()
                .observeOn(main)
                .subscribe(ignored -> synchronizeSession());
    }

    public LiveData<State> getState() {
        synchronizeSession();
        return state;
    }

    public void refreshSessions() {
        if (synchronizeSession()) {
            cancel(Operation.SESSION_PAGE);
            loadSessions(1);
        }
    }

    public void loadNextSessions() {
        if (synchronizeSession() && !pending.containsKey(Operation.SESSION_PAGE)
                && (sessions.page() == 0 || sessions.hasMore())) {
            loadSessions(sessions.page() + 1);
        }
    }

    public void retrySessions() {
        if (synchronizeSession() && sessions.status() == ChatPageState.Status.ERROR) {
            loadSessions(requestedSessionPage);
        }
    }

    public void createSession(@Nullable String title) {
        if (!synchronizeSession() || pending.containsKey(Operation.CREATE)) {
            return;
        }
        long requestGeneration = generation;
        long requestSelection = selection;
        createAction = Resource.loading();
        request(Operation.CREATE, () -> createSession.execute(title),
                "Lỗi tạo phiên chat.", result -> {
                    createAction = result;
                    publish();
                    if (result.getStatus() != Resource.Status.SUCCESS
                            || !sessionManager.isCurrentSession(requestGeneration) || cleared) {
                        return;
                    }
                    if (selection == requestSelection) {
                        openSession(result.getData().getId());
                    }
                    if (sessionManager.isCurrentSession(requestGeneration)) {
                        refreshSessions();
                    }
                });
    }

    public void openSession(int sessionId) {
        if (!synchronizeSession() || sessionId <= 0 || Integer.valueOf(sessionId).equals(openSessionId)) {
            return;
        }
        cancel(Operation.MESSAGE_PAGE);
        selection++;
        openSessionId = sessionId;
        messages = ChatPageState.idle();
        sentMessages.clear();
        sendAction = Resource.idle();
        loadMessages(sessionId, 1);
    }

    public void refreshMessages() {
        if (synchronizeSession() && openSessionId != null) {
            cancel(Operation.MESSAGE_PAGE);
            loadMessages(openSessionId, 1);
        }
    }

    public void loadNextMessages() {
        if (synchronizeSession() && openSessionId != null && !pending.containsKey(Operation.MESSAGE_PAGE)
                && (messages.page() == 0 || messages.hasMore())) {
            loadMessages(openSessionId, messages.page() + 1);
        }
    }

    public void retryMessages() {
        if (synchronizeSession() && openSessionId != null
                && messages.status() == ChatPageState.Status.ERROR) {
            loadMessages(openSessionId, requestedMessagePage);
        }
    }

    public void sendMessage(String content) {
        if (!synchronizeSession() || openSessionId == null || pending.containsKey(Operation.SEND)) {
            return;
        }
        int sessionId = openSessionId;
        long requestSelection = selection;
        sendAction = Resource.loading();
        request(Operation.SEND, () -> sendMessage.execute(sessionId, content),
                "Lỗi gửi tin nhắn.", result -> {
                    // An in-flight write remains guarded across selections, but only its
                    // original selection can consume the result.
                    if (selection == requestSelection) {
                        sendAction = result;
                        if (result.getStatus() == Resource.Status.SUCCESS
                                && result.getData().getChatSessionId() == sessionId
                                && !hasLoadedMessage(result.getData().getId())) {
                            sentMessages.add(result.getData());
                        }
                    }
                    publish();
                });
    }

    private void loadSessions(int page) {
        requestedSessionPage = page;
        sessions = sessions.loading();
        request(Operation.SESSION_PAGE, () -> getSessions.execute(page, SESSION_PAGE_SIZE),
                "Lỗi tải danh sách phiên chat.", result -> {
                    sessions = result.getStatus() == Resource.Status.SUCCESS
                            ? sessions.loaded(result.getData(), page == 1, ChatSession::getId)
                            : sessions.failed(result.getMessage());
                    publish();
                });
    }

    private void loadMessages(int sessionId, int page) {
        requestedMessagePage = page;
        messages = messages.loading();
        request(Operation.MESSAGE_PAGE, () -> getMessages.execute(sessionId, page, MESSAGE_PAGE_SIZE),
                "Lỗi tải danh sách tin nhắn.", result -> {
                    messages = result.getStatus() == Resource.Status.SUCCESS
                            ? messages.loaded(result.getData(), page == 1, ChatMessage::getId)
                            : messages.failed(result.getMessage());
                    if (result.getStatus() == Resource.Status.SUCCESS) {
                        sentMessages.removeIf(message -> hasLoadedMessage(message.getId()));
                    }
                    publish();
                });
    }

    private boolean hasLoadedMessage(int id) {
        for (ChatMessage message : messages.items()) {
            if (message.getId() == id) {
                return true;
            }
        }
        return false;
    }

    private <T> void request(Operation operation, Supplier<Single<Resource<T>>> source,
                             String error, Consumer<Resource<T>> complete) {
        long requestGeneration = generation;
        SerialDisposable request = new SerialDisposable();
        pending.put(operation, request);
        publish();
        if (request.isDisposed() || !sessionManager.isCurrentSession(requestGeneration)) {
            return;
        }
        request.set(Single.defer(() -> sessionManager.isCurrentSession(requestGeneration)
                        ? source.get() : Single.<Resource<T>>never())
                .subscribeOn(io)
                .observeOn(main)
                .subscribe(
                        result -> finish(operation, request, requestGeneration, result, complete),
                        failure -> finish(operation, request, requestGeneration, Resource.error(error), complete)));
    }

    private <T> void finish(Operation operation, SerialDisposable request, long requestGeneration,
                            Resource<T> result, Consumer<Resource<T>> complete) {
        if (synchronizeSession() && generation == requestGeneration && pending.get(operation) == request) {
            pending.remove(operation);
            complete.accept(result);
        }
    }

    private void cancel(Operation operation) {
        SerialDisposable request = pending.remove(operation);
        if (request != null) {
            request.dispose();
        }
    }

    private boolean synchronizeSession() {
        if (cleared) {
            return false;
        }
        long current = sessionManager.getSessionGeneration();
        if (generation != current) {
            generation = current;
            resetChat();
            publish();
        }
        return sessionManager.isCurrentSession(generation);
    }

    private void resetChat() {
        for (Operation operation : Operation.values()) {
            cancel(operation);
        }
        selection++;
        openSessionId = null;
        sessions = ChatPageState.idle();
        messages = ChatPageState.idle();
        sentMessages.clear();
        createAction = Resource.idle();
        sendAction = Resource.idle();
    }

    private void publish() {
        // Preserve the server page order and append confirmed sends outside those pages.
        List<ChatMessage> visible = ChatPageState.merge(messages.items(), sentMessages, ChatMessage::getId);
        boolean active = !cleared && sessionManager.isCurrentSession(generation);
        if (!active) {
            state.setValue(new State(false, ChatPageState.idle(), null, ChatPageState.idle(),
                    Collections.emptyList(), Resource.idle(), Resource.idle(), false));
            return;
        }
        state.setValue(new State(true, sessions, openSessionId, messages, visible, createAction,
                sendAction, pending.containsKey(Operation.SEND)));
    }

    @Override
    protected void onCleared() {
        cleared = true;
        sessionChanges.dispose();
        resetChat();
        publish();
        super.onCleared();
    }
}
