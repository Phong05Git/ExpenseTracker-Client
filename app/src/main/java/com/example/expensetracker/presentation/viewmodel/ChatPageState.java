package com.example.expensetracker.presentation.viewmodel;

import androidx.annotation.Nullable;

import com.example.expensetracker.domain.model.PagedResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;

/** A snapshot of the loaded pages. Metadata comes from the last successful server response. */
public record ChatPageState<T>(
        Status status,
        List<T> items,
        int page,
        int pageSize,
        int totalItems,
        int totalPages,
        @Nullable String error) {

    public enum Status {
        IDLE, LOADING, EMPTY, SUCCESS, ERROR, RELOAD_REQUIRED
    }

    public ChatPageState {
        items = Collections.unmodifiableList(new ArrayList<>(items));
    }

    static <T> ChatPageState<T> idle() {
        return new ChatPageState<>(Status.IDLE, Collections.emptyList(), 0, 0, 0, 0, null);
    }

    public boolean hasMore() {
        return status != Status.RELOAD_REQUIRED && page < totalPages;
    }

    ChatPageState<T> loading() {
        return new ChatPageState<>(Status.LOADING, items, page, pageSize, totalItems, totalPages, null);
    }

    ChatPageState<T> failed(String message) {
        return new ChatPageState<>(Status.ERROR, items, page, pageSize, totalItems, totalPages, message);
    }

    ChatPageState<T> reloadRequired() {
        return new ChatPageState<>(Status.RELOAD_REQUIRED, items, page, pageSize, totalItems, totalPages, null);
    }

    ChatPageState<T> loaded(PagedResult<T> result, boolean replace, ToIntFunction<T> id) {
        List<T> merged = merge(replace ? Collections.emptyList() : items, result.getItems(), id);
        return withPage(result, merged);
    }

    ChatPageState<T> prepended(PagedResult<T> result, ToIntFunction<T> id) {
        return withPage(result, merge(result.getItems(), items, id));
    }

    private ChatPageState<T> withPage(PagedResult<T> result, List<T> merged) {
        return new ChatPageState<>(merged.isEmpty() ? Status.EMPTY : Status.SUCCESS, merged,
                result.getPage(), result.getPageSize(), result.getTotalItems(),
                result.getTotalPages(), null);
    }

    static <T> List<T> merge(List<T> first, List<T> second, ToIntFunction<T> id) {
        Map<Integer, T> byId = new LinkedHashMap<>();
        for (T item : first) {
            byId.put(id.applyAsInt(item), item);
        }
        for (T item : second) {
            byId.put(id.applyAsInt(item), item);
        }
        return new ArrayList<>(byId.values());
    }
}
