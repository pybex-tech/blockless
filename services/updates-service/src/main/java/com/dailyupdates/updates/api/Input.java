package com.dailyupdates.updates.api;

import java.util.List;

final class Input {

    private Input() {
    }

    /** Null if there is nothing but spaces. */
    static String text(String text) {
        return text == null || text.isBlank() ? null : text.strip();
    }

    static List<String> list(List<String> ids) {
        return ids == null ? List.of() : ids.stream().distinct().toList();
    }
}
