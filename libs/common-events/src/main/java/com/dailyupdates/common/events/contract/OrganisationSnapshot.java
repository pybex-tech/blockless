package com.dailyupdates.common.events.contract;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.List;

/** Data on {@code people.organisation.v1}. */
public record OrganisationSnapshot(
        String id,
        String name,
        String timeZone,
        List<DayOfWeek> workingDays,
        LocalTime workStartsAt,
        LocalTime workEndsAt,
        LocalTime reminderAt,
        long version) {
}
