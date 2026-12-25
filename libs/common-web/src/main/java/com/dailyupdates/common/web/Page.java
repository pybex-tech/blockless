package com.dailyupdates.common.web;

import java.util.List;
import java.util.function.Function;

/** One page of a list. Send nextCursor back to get the next one; null means this is the last. */
public record Page<T>(List<T> items, String nextCursor) {

    /** @param found up to limit + 1 items; the extra one shows there is another page */
    public static <S, T> Page<T> of(List<S> found, int limit, Function<S, Cursor> cursor, Function<List<S>, List<T>> view) {
        boolean more = found.size() > limit;
        List<S> page = more ? found.subList(0, limit) : found;
        return new Page<>(view.apply(page), more ? cursor.apply(page.getLast()).encode() : null);
    }
}
