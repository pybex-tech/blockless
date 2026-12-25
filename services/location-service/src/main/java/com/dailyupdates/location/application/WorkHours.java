package com.dailyupdates.location.application;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import com.dailyupdates.common.directory.OrganisationCopy;
import com.dailyupdates.common.directory.WorkCalendar;
import org.springframework.stereotype.Component;

@Component
class WorkHours {

    private final WorkCalendar calendar;

    WorkHours(WorkCalendar calendar) {
        this.calendar = calendar;
    }

    /** When work ends that day, or empty if this person isn't at work at that time. An unknown organisation is never at work. */
    Optional<Instant> endOfWork(OrganisationCopy organisation, String personId, Instant time) {
        return Optional.ofNullable(endOfWork(organisation, List.of(personId), time).get(personId));
    }

    /** The same for many people. Those who aren't at work are left out. */
    Map<String, Instant> endOfWork(OrganisationCopy organisation, Collection<String> personIds, Instant time) {
        if (!inHours(organisation, time)) {
            return Map.of();
        }
        LocalDate day = LocalDate.ofInstant(time, organisation.zone());
        Instant end = day.atTime(organisation.workEndsAt()).atZone(organisation.zone()).toInstant();
        return calendar.working(organisation, personIds, day).stream().collect(Collectors.toMap(Function.identity(), id -> end));
    }

    /** For checking many times of one person. Looks up each day only once. */
    Predicate<Instant> atWork(OrganisationCopy organisation, String personId) {
        Map<LocalDate, Boolean> days = new HashMap<>();
        return time -> inHours(organisation, time) && days.computeIfAbsent(LocalDate.ofInstant(time, organisation.zone()),
                day -> calendar.isWorkingDay(organisation, personId, day));
    }

    private static boolean inHours(OrganisationCopy organisation, Instant time) {
        if (organisation == null) {
            return false;
        }
        LocalTime local = LocalTime.ofInstant(time, organisation.zone());
        return !local.isBefore(organisation.workStartsAt()) && local.isBefore(organisation.workEndsAt());
    }
}
