package com.dailyupdates.common.security;

import java.util.List;

import org.springframework.security.access.AccessDeniedException;

/** Limits an /internal endpoint to the services that need it. */
public final class InternalCallers {

    public static final String IDENTITY = "identity-service";
    public static final String UPDATES = "updates-service";
    public static final String NOTIFICATION = "notification-service";
    public static final String CALENDAR = "calendar-service";

    private InternalCallers() {
    }

    /** @param caller the principal of an internal request, which is the calling service's name */
    public static void allowOnly(String caller, String... services) {
        if (!List.of(services).contains(caller)) {
            throw new AccessDeniedException(caller + " may not call this");
        }
    }
}
