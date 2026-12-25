package com.dailyupdates.common.events.contract;

/** Data on {@code identity.session.v1}. */
public record SessionEnded(
        String sessionId,
        String personId) {
}
