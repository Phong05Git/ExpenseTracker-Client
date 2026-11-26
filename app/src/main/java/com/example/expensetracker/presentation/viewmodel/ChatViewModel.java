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
import com.example.expensetracker.domain.model.PagedResult;
import com.example.expensetracker.domain.usecase.chat.CreateChatSessionUseCase;
import com.example.expensetracker.domain.usecase.chat.GetChatMessagesUseCase;
import com.example.expensetracker.domain.usecase.chat.GetChatSessionsUseCase;
import com.example.expensetracker.domain.usecase.chat.SendChatMessageUseCase;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

    private enum HistoryLoad {
        FIRST, NEWEST, OLDER
    }

    public record State(
            boolean sessionActive,
            ChatPageState<ChatSession> sessions,
            @Nullable Integer openSessionId,
            ChatPageState<ChatMessage> messages,
            List<ChatMessage> visibleMessages,
            Resource<ChatSession> createAction,
            Resource<ChatMessage> sendAction,
            @Nullable String unconfirmedDraft,
            boolean sendInFlight) {

        public State {
            visibleMessages = Collections.unmodifiableList(new ArrayList<>(visibleMessages));
        }

        public boolean canLoadOlderMessages() {
            return messages.status() == ChatPageState.Status.SUCCESS && messages.page() > 1;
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
    private HistoryLoad requestedHistoryLoad;
    private PagedResult<ChatMessage> firstMessagePage;
    private ChatPageState<ChatSession> sessions = ChatPageState.idle();
    private ChatPageState<ChatMessage> messages = ChatPageState.idle();
    private final List<ChatMessage> sentMessages = new ArrayList<>();
    private final Map<Integer, String> drafts = new HashMap<>();
    private final Map<Integer, String> unconfirmedDrafts = new HashMap<>();
    private String historyQuery = "";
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
                && sessions.status() != ChatPageState.Status.RELOAD_REQUIRED
                && sessions.status() != ChatPageState.Status.ERROR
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
        firstMessagePage = null;
        sentMessages.clear();
        sendAction = Resource.idle();
        loadMessages(sessionId, 1, HistoryLoad.FIRST);
    }

    public void refreshMessages() {
        if (synchronizeSession() && openSessionId != null) {
            cancel(Operation.MESSAGE_PAGE);
            loadMessages(openSessionId, 1, HistoryLoad.FIRST);
        }
    }

    public void loadOlderMessages() {
        if (synchronizeSession() && openSessionId != null && !pending.containsKey(Operation.MESSAGE_PAGE)
                && messages.status() == ChatPageState.Status.SUCCESS && messages.page() > 1) {
            int page = messages.page() - 1;
            if (page == 1) {
                acceptMessagePage(openSessionId, page, HistoryLoad.OLDER, firstMessagePage);
            } else {
                loadMessages(openSessionId, page, HistoryLoad.OLDER);
            }
        }
    }

    public void retryMessages() {
        if (synchronizeSession() && openSessionId != null
                && messages.status() == ChatPageState.Status.ERROR) {
            loadMessages(openSessionId, requestedMessagePage, requestedHistoryLoad);
        }
    }

    public void reconcileUnconfirmedSend() {
        if (synchronizeSession() && unconfirmedDrafts.containsKey(openSessionId)
                && !pending.containsKey(Operation.MESSAGE_PAGE)) {
            // A history read can inform the user but cannot correlate a row with this POST.
            loadMessages(openSessionId, 1, HistoryLoad.FIRST);
        }
    }

    public void discardUnconfirmedDraft() {
        if (synchronizeSession() && unconfirmedDrafts.remove(openSessionId) != null) {
            drafts.remove(openSessionId);
            sendAction = Resource.idle();
            publish();
        }
    }

    public void sendMessage(String content) {
        if (!synchronizeSession() || openSessionId == null || pending.containsKey(Operation.SEND)
                || unconfirmedDrafts.containsKey(openSessionId)) {
            return;
        }
        int sessionId = openSessionId;
        long requestSelection = selection;
        long requestGeneration = generation;
        sendAction = Resource.loading();
        request(Operation.SEND, () -> sendMessage.execute(sessionId, content, requestGeneration),
                "Lỗi gửi tin nhắn.", result -> {
                    if (result.getStatus() == Resource.Status.UNCONFIRMED) {
                        unconfirmedDrafts.put(sessionId, content);
                    }
                    if (result.getStatus() == Resource.Status.SUCCESS) {
                        drafts.remove(sessionId, content);
                    }
                    // An in-flight write remains guarded across selections, but only its
                    // original selection can consume a confirmation or a definitive error.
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

    public String draftFor(int sessionId) {
        return synchronizeSession() ? drafts.getOrDefault(sessionId, "") : "";
    }

    public void updateDraft(int sessionId, String value) {
        if (synchronizeSession() && Integer.valueOf(sessionId).equals(openSessionId)
                && !unconfirmedDrafts.containsKey(sessionId)) {
            if (value.isEmpty()) {
                drafts.remove(sessionId);
            } else {
                drafts.put(sessionId, value);
            }
        }
    }

    public String getHistoryQuery() {
        return synchronizeSession() ? historyQuery : "";
    }

    public void setHistoryQuery(String value) {
        if (synchronizeSession()) {
            historyQuery = value;
        }
    }

    private void loadSessions(int page) {
        requestedSessionPage = page;
        sessions = sessions.loading();
        request(Operation.SESSION_PAGE, () -> getSessions.execute(page, SESSION_PAGE_SIZE),
                "Lỗi tải danh sách phiên chat.", result -> {
                    sessions = result.getStatus() == Resource.Status.SUCCESS
                            ? acceptSessionPage(page, result.getData())
                            : sessions.failed(result.getMessage());
                    publish();
                });
    }

    private ChatPageState<ChatSession> acceptSessionPage(int page, PagedResult<ChatSession> result) {
        int total = result.getTotalItems();
        int pages = result.getTotalPages();
        long offset = (page - 1L) * SESSION_PAGE_SIZE;
        long expectedPages = (total + (long) SESSION_PAGE_SIZE - 1) / SESSION_PAGE_SIZE;
        long expectedItems = Math.max(0, Math.min(SESSION_PAGE_SIZE, total - offset));
        boolean continued = page > 1;
        if (result.getPage() != page || result.getPageSize() != SESSION_PAGE_SIZE || total < 0
                || pages != expectedPages || result.getItems().size() != expectedItems
                || (continued && (total != sessions.totalItems() || pages != sessions.totalPages()))) {
            return sessions.reloadRequired();
        }

        Set<Integer> ids = new HashSet<>();
        if (continued) {
            for (ChatSession session : sessions.items()) {
                ids.add(session.getId());
            }
        }
        for (ChatSession session : result.getItems()) {
            if (!ids.add(session.getId())) {
                return sessions.reloadRequired();
            }
        }
        return sessions.loaded(result, !continued, ChatSession::getId);
    }

    private void loadMessages(int sessionId, int page, HistoryLoad load) {
        requestedMessagePage = page;
        requestedHistoryLoad = load;
        messages = messages.loading();
        request(Operation.MESSAGE_PAGE, () -> getMessages.execute(sessionId, page, MESSAGE_PAGE_SIZE),
                "Lỗi tải danh sách tin nhắn.", result -> {
                    if (result.getStatus() == Resource.Status.SUCCESS) {
                        acceptMessagePage(sessionId, page, load, result.getData());
                    } else {
                        messages = messages.failed(result.getMessage());
                        publish();
                    }
                });
    }

    private void acceptMessagePage(int sessionId, int page, HistoryLoad load,
                                   @Nullable PagedResult<ChatMessage> result) {
        if (!validMessagePage(sessionId, page, load, result)) {
            messages = messages.reloadRequired();
        } else {
            if (load == HistoryLoad.FIRST) {
                // The API sorts ascending. Keep page one as a reusable oldest page and use
                // its metadata to request the newest page before displaying the history.
                firstMessagePage = result;
                if (result.getTotalPages() > 1) {
                    loadMessages(sessionId, result.getTotalPages(), HistoryLoad.NEWEST);
                    return;
                }
            }
            messages = load == HistoryLoad.OLDER
                    ? messages.prepended(result, ChatMessage::getId)
                    : messages.loaded(result, true, ChatMessage::getId);
            sentMessages.removeIf(message -> hasLoadedMessage(message.getId()));
        }
        publish();
    }

    private boolean validMessagePage(int sessionId, int page, HistoryLoad load,
                                     @Nullable PagedResult<ChatMessage> result) {
        if (result == null || result.getPage() != page || result.getPageSize() != MESSAGE_PAGE_SIZE) {
            return false;
        }
        int total = result.getTotalItems();
        int pages = result.getTotalPages();
        long offset = (page - 1L) * MESSAGE_PAGE_SIZE;
        if (total < 0 || (page > 1 && offset >= total)
                || pages != (total + (long) MESSAGE_PAGE_SIZE - 1) / MESSAGE_PAGE_SIZE
                || result.getItems().size() != Math.min(MESSAGE_PAGE_SIZE, total - offset)
                || (load != HistoryLoad.FIRST && (firstMessagePage == null
                    || total != firstMessagePage.getTotalItems()))) {
            return false;
        }
        Set<Integer> ids = new HashSet<>();
        if (load == HistoryLoad.OLDER) {
            for (ChatMessage message : messages.items()) {
                ids.add(message.getId());
            }
        }
        if (page > 1) {
            if (load == HistoryLoad.OLDER && page != messages.page() - 1) {
                return false;
            }
            for (ChatMessage message : firstMessagePage.getItems()) {
                ids.add(message.getId());
            }
        }
        for (ChatMessage message : result.getItems()) {
            if (message.getChatSessionId() != sessionId || !ids.add(message.getId())) {
                return false;
            }
        }
        return true;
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
        firstMessagePage = null;
        sentMessages.clear();
        drafts.clear();
        unconfirmedDrafts.clear();
        historyQuery = "";
        createAction = Resource.idle();
        sendAction = Resource.idle();
    }

    private void publish() {
        // Preserve the server page order and append confirmed sends outside those pages.
        List<ChatMessage> visible = ChatPageState.merge(messages.items(), sentMessages, ChatMessage::getId);
        boolean active = !cleared && sessionManager.isCurrentSession(generation);
        if (!active) {
            state.setValue(new State(false, ChatPageState.idle(), null, ChatPageState.idle(),
                    Collections.emptyList(), Resource.idle(), Resource.idle(), null, false));
            return;
        }
        String unconfirmedDraft = unconfirmedDrafts.get(openSessionId);
        state.setValue(new State(true, sessions, openSessionId, messages, visible, createAction,
                unconfirmedDraft == null ? sendAction : Resource.unconfirmed(),
                unconfirmedDraft, pending.containsKey(Operation.SEND)));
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
