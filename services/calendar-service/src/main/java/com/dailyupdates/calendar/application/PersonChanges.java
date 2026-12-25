package com.dailyupdates.calendar.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import com.dailyupdates.calendar.domain.Connection;
import com.dailyupdates.calendar.domain.PersonDays;
import com.dailyupdates.common.directory.PersonCopy;
import com.dailyupdates.common.directory.PersonEventHandler;
import com.dailyupdates.common.events.EventEnvelope;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

/** Forgets people who leave. After any other change syncs soon, because they may have a new work e-mail. */
@Component
class PersonChanges implements PersonEventHandler {

    private final MongoTemplate mongo;
    private final CalendarEvents events;
    private final Clock clock;
    private final Duration syncAfter;

    /** @param syncAfter long enough to take in a whole list of new people at once */
    PersonChanges(MongoTemplate mongo, CalendarEvents events, Clock clock, @Value("${app.sync-after-change:30s}") Duration syncAfter) {
        this.mongo = mongo;
        this.events = events;
        this.clock = clock;
        this.syncAfter = syncAfter;
    }

    @Override
    public void handle(EventEnvelope event, PersonCopy person) {
        if (person.isDeactivated()) {
            PersonDays known = mongo.findById(person.id(), PersonDays.class);
            if (known != null && (known.microsoftId() != null || !known.dates().isEmpty())) {
                events.person(mongo.save(new PersonDays(person.id(), person.organisationId(), null, List.of(), known.version())),
                        event.actorId());
            }
            return;
        }
        Instant soon = clock.instant().plus(syncAfter).truncatedTo(ChronoUnit.MILLIS);
        mongo.updateFirst(Query.query(Criteria.where("_id").is(person.organisationId()).and("nextSyncAt").gt(soon)),
                Update.update("nextSyncAt", soon), Connection.class);
    }
}
