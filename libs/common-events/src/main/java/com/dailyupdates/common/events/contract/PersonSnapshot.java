package com.dailyupdates.common.events.contract;

import java.util.List;

/** Data on {@code people.person.v1}. Never carries the phone number. */
public record PersonSnapshot(
        String id,
        String name,
        String role,
        String managerId,
        String status,
        List<String> startingProjectIds,
        long version) {
}
