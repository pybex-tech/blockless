package com.dailyupdates.common.web;

/** Reads the If-Match header, which carries the version the person was looking at. */
public final class IfMatch {

    private IfMatch() {
    }

    public static void check(String header, Long currentVersion) {
        if (header == null || header.isBlank()) {
            throw ApiException.invalid("IF_MATCH_REQUIRED", "Send the version you are changing in If-Match");
        }
        long expected;
        try {
            expected = Long.parseLong(header.strip().replace("\"", ""));
        } catch (NumberFormatException e) {
            throw ApiException.invalid("INVALID_INPUT", "If-Match must be a version number");
        }
        if (currentVersion == null || currentVersion != expected) {
            throw ApiException.staleVersion();
        }
    }
}
