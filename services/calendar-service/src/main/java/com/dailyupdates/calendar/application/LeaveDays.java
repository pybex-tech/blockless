package com.dailyupdates.calendar.application;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;

import com.dailyupdates.calendar.application.Microsoft.Period;
import com.dailyupdates.common.directory.OrganisationCopy;

/** Turns periods into days off. A day counts only if all of the organisation's work hours are covered, so half a day off doesn't. */
final class LeaveDays {

    private LeaveDays() {
    }

    static List<LocalDate> in(List<Period> periods, OrganisationCopy organisation, LocalDate first, LocalDate last) {
        List<Period> sorted = periods.stream().sorted(Comparator.comparing(Period::start)).toList();
        return first.datesUntil(last.plusDays(1)).filter(day -> isCovered(day, sorted, organisation)).toList();
    }

    private static boolean isCovered(LocalDate day, List<Period> sorted, OrganisationCopy organisation) {
        Instant covered = day.atTime(organisation.workStartsAt()).atZone(organisation.zone()).toInstant();
        Instant end = day.atTime(organisation.workEndsAt()).atZone(organisation.zone()).toInstant();
        for (Period period : sorted) {
            if (period.start().isAfter(covered)) {
                break;
            }
            covered = period.end().isAfter(covered) ? period.end() : covered;
        }
        return !covered.isBefore(end);
    }
}
