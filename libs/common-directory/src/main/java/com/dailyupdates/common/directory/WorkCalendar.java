package com.dailyupdates.common.directory;

import java.time.LocalDate;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

/**
 * Answers "is this a working day for this person?" from the organisation's working week, company holidays and the person's
 * leave. A service gets one by setting {@code app.follow-days-off}.
 */
public class WorkCalendar {

    private final MongoTemplate mongo;

    WorkCalendar(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    public boolean isWorkingDay(OrganisationCopy organisation, String personId, LocalDate date) {
        return !working(organisation, List.of(personId), date).isEmpty();
    }

    /** Who of these people works on this day. */
    public Set<String> working(OrganisationCopy organisation, Collection<String> personIds, LocalDate date) {
        if (personIds.isEmpty() || !organisation.workingDays().contains(date.getDayOfWeek())
                || !off(List.of(organisation.id()), date).isEmpty()) {
            return Set.of();
        }
        Set<String> working = new HashSet<>(personIds);
        working.removeAll(onLeave(personIds, date));
        return working;
    }

    /** Who of these people is on leave on this day. Doesn't look at weekends and holidays. */
    public Set<String> onLeave(Collection<String> personIds, LocalDate date) {
        return off(personIds, date);
    }

    private Set<String> off(Collection<String> ids, LocalDate date) {
        return mongo.find(Query.query(Criteria.where("_id").in(ids).and("dates").is(date)), DaysOffCopy.class).stream()
                .map(DaysOffCopy::id).collect(Collectors.toSet());
    }
}
