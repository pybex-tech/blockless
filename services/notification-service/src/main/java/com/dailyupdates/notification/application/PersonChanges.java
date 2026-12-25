package com.dailyupdates.notification.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import com.dailyupdates.common.directory.PersonCopy;
import com.dailyupdates.common.directory.PersonEventHandler;
import com.dailyupdates.common.events.EventEnvelope;
import com.dailyupdates.common.events.contract.SessionEnded;
import com.dailyupdates.common.mongo.Ids;
import com.dailyupdates.notification.domain.Delivery;
import com.dailyupdates.notification.domain.Device;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

/** Invites new people, and stops alerts for those who leave or sign out. */
@Service
public class PersonChanges implements PersonEventHandler {

    private static final Duration INVITE_WITHIN = Duration.ofHours(24);

    private final MongoTemplate mongo;
    private final EventAlerts events;
    private final Clock clock;

    PersonChanges(MongoTemplate mongo, EventAlerts events, Clock clock) {
        this.mongo = mongo;
        this.events = events;
        this.clock = clock;
    }

    @Override
    public void handle(EventEnvelope event, PersonCopy person) {
        if (event.type().equals("PERSON_INVITED") && "INVITED".equals(person.status()) && events.isRecent(event)) {
            Instant now = clock.instant();
            mongo.insert(new Delivery(Ids.next(), Delivery.Kind.INVITE, person.organisationId(), person.id(), null, null,
                    null, null, Map.of(), 0, now, now.plus(INVITE_WITHIN)));
        }
        if (person.isDeactivated()) {
            Query theirs = Query.query(Criteria.where("personId").is(person.id()));
            mongo.remove(theirs, Device.class);
            mongo.remove(theirs, Delivery.class);
        }
    }

    public void onSessionEnded(SessionEnded session) {
        mongo.remove(Query.query(Criteria.where("personId").is(session.personId()).and("sessionId").is(session.sessionId())), Device.class);
    }
}
