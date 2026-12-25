package com.dailyupdates.location.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

import com.dailyupdates.common.directory.Directory;
import com.dailyupdates.common.directory.OrganisationCopy;
import com.dailyupdates.common.directory.PersonCopy;
import com.dailyupdates.common.mongo.Ids;
import com.dailyupdates.common.mongo.MongoTransactions;
import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.common.web.ApiException;
import com.dailyupdates.location.domain.ConsentRecord;
import com.dailyupdates.location.domain.Position;
import com.dailyupdates.location.domain.Sharing;
import com.dailyupdates.location.domain.Sharing.Choice;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

/** What a person does with their own location. The server decides what is kept, whatever the app sends. */
@Service
public class SharingService {

    private static final Logger log = LoggerFactory.getLogger(SharingService.class);
    /** Phone clocks are rarely exact. */
    private static final Duration CLOCK_DIFFERENCE = Duration.ofMinutes(5);
    /** How long a phone can be offline and still add to the history. */
    private static final Duration OLDEST = Duration.ofHours(24);

    public record Ping(double lat, double lng, Double accuracyMetres, Instant recordedAt) {
        @Override
        public String toString() {
            return "Ping[hidden]";
        }
    }

    public record Received(int accepted, int discarded, Instant sharingUntil) {
    }

    public record Named(String id, String name) {
    }

    /**
     * @param consent      null if the consent screen hasn't been answered
     * @param sharing      the person's own switch
     * @param state        what their manager sees
     * @param sharingUntil when sharing stops by itself today. Null if nothing is being shared now
     */
    public record MyLocation(Choice consent, String consentTextVersion, boolean sharing, LocationState state, Instant sharingUntil,
                             Instant lastSentAt, Named manager) {
    }

    private final MongoTemplate mongo;
    private final MongoTransactions transactions;
    private final Directory directory;
    private final WorkHours workHours;
    private final LivePositions live;
    private final Clock clock;
    private final boolean keepHistory;

    SharingService(MongoTemplate mongo, MongoTransactions transactions, Directory directory, WorkHours workHours,
                   LivePositions live, Clock clock, @Value("${app.keep-history}") boolean keepHistory) {
        this.mongo = mongo;
        this.transactions = transactions;
        this.directory = directory;
        this.workHours = workHours;
        this.live = live;
        this.clock = clock;
        this.keepHistory = keepHistory;
    }

    public MyLocation get(CurrentPerson me) {
        return view(me, mongo.findById(me.id(), Sharing.class));
    }

    /** Allowing turns sharing on. Declining turns it off and deletes the history. Repeating the same choice changes nothing. */
    public MyLocation choose(CurrentPerson me, Choice choice, String textVersion) {
        Sharing saved = transactions.run(() -> {
            Sharing known = mongo.findById(me.id(), Sharing.class);
            if (known != null && known.consent() == choice && known.consentTextVersion().equals(textVersion)) {
                return known;
            }
            Instant now = now();
            mongo.insert(new ConsentRecord(Ids.next(), me.organisationId(), me.id(), choice, textVersion, now));
            boolean alreadyAllowed = known != null && known.consent() == Choice.ALLOWED;
            // Agreeing to a newer text doesn't turn sharing back on for someone who had it off
            boolean on = choice == Choice.ALLOWED && (!alreadyAllowed || known.on());
            Instant changedAt = known != null && known.on() == on ? known.changedAt() : now;
            return mongo.save(new Sharing(me.id(), me.organisationId(), on, changedAt, choice, textVersion, now,
                    known == null ? null : known.lastRecordedAt(), known == null ? null : known.lastSentAt()));
        });
        if (choice == Choice.DECLINED) {
            removeLive(me.id());
            deleteHistory(me.id());
        }
        return view(me, saved);
    }

    public MyLocation turn(CurrentPerson me, boolean on) {
        Sharing saved = transactions.run(() -> {
            Sharing known = mongo.findById(me.id(), Sharing.class);
            if (known == null || known.consent() != Choice.ALLOWED) {
                if (on) {
                    throw ApiException.conflict("CONSENT_REQUIRED", "Allow location first");
                }
                return known;
            }
            return known.on() == on ? known : mongo.save(known.turned(on, now()));
        });
        if (!on) {
            removeLive(me.id());
        }
        return view(me, saved);
    }

    /**
     * Keeps only positions from work hours, since sharing was turned on, and newer than the last one kept. So a batch
     * sent twice needs no Idempotency-Key, and the app can forget everything it sent, whatever the answer says.
     */
    public Received receive(CurrentPerson me, List<Ping> pings) {
        Instant now = now();
        OrganisationCopy organisation = directory.organisation(me.organisationId());
        PersonCopy person = directory.person(me.organisationId(), me.id());
        Predicate<Instant> atWork = workHours.atWork(organisation, me.id());
        List<Position> usable = person == null || person.isDeactivated() ? List.of() : pings.stream()
                .filter(ping -> ping.recordedAt().isAfter(now.minus(OLDEST)) && ping.recordedAt().isBefore(now.plus(CLOCK_DIFFERENCE)))
                .map(ping -> new Position(me.id(), ping.lat(), ping.lng(), ping.accuracyMetres(),
                        ping.recordedAt().isAfter(now) ? now : ping.recordedAt().truncatedTo(ChronoUnit.MILLIS)))
                .filter(position -> atWork.test(position.recordedAt()))
                .sorted(Comparator.comparing(Position::recordedAt)).toList();
        List<Position> accepted = usable.isEmpty() ? List.of() : claim(me.id(), usable, now);
        Optional<Instant> endOfWork = workHours.endOfWork(organisation, me.id(), now);
        if (!accepted.isEmpty()) {
            if (keepHistory) {
                mongo.insert(accepted, Position.class);
            }
            endOfWork.ifPresent(end -> showLive(accepted.getLast(), now, end));
        }
        Sharing sharing = mongo.findById(me.id(), Sharing.class);
        return new Received(accepted.size(), pings.size() - accepted.size(),
                sharing != null && sharing.on() ? endOfWork.orElse(null) : null);
    }

    public void deleteHistory(String personId) {
        mongo.remove(Query.query(Criteria.where("personId").is(personId)), Position.class);
    }

    /** For someone who can no longer sign in. Runs inside the transaction that handles the event. */
    void turnOff(String personId) {
        Sharing known = mongo.findById(personId, Sharing.class);
        if (known != null) {
            mongo.save(known.turned(false, now()));
        }
    }

    void removeLive(String personId) {
        try {
            live.remove(personId);
        } catch (DataAccessException e) { // still hidden, because readers check what the person chose
            log.warn("Could not remove a live position: {}", e.getClass().getSimpleName());
        }
    }

    /** Checks the switch and marks these as received in one step, so turning sharing off can't be overtaken. */
    private List<Position> claim(String personId, List<Position> positions, Instant now) {
        Instant newest = positions.getLast().recordedAt();
        Sharing before = mongo.findAndModify(Query.query(Criteria.where("_id").is(personId).and("on").is(true).and("changedAt").lte(newest)
                        .orOperator(Criteria.where("lastRecordedAt").is(null), Criteria.where("lastRecordedAt").lt(newest))),
                Update.update("lastRecordedAt", newest).set("lastSentAt", now), Sharing.class);
        return before == null ? List.of() : positions.stream()
                .filter(position -> !position.recordedAt().isBefore(before.changedAt())
                        && (before.lastRecordedAt() == null || position.recordedAt().isAfter(before.lastRecordedAt()))).toList();
    }

    private void showLive(Position newest, Instant now, Instant endOfWork) {
        try {
            live.save(newest, Duration.between(now, endOfWork).plusSeconds(1));
        } catch (DataAccessException e) { // the next position is only minutes away
            log.warn("Could not save a live position: {}", e.getClass().getSimpleName());
        }
    }

    private MyLocation view(CurrentPerson me, Sharing sharing) {
        Optional<Instant> endOfWork = workHours.endOfWork(directory.organisation(me.organisationId()), me.id(), clock.instant());
        Position position = live.find(List.of(me.id())).get(me.id());
        PersonCopy person = directory.person(me.organisationId(), me.id());
        PersonCopy manager = person == null ? null : directory.person(me.organisationId(), person.managerId());
        boolean on = sharing != null && sharing.on();
        return new MyLocation(sharing == null ? null : sharing.consent(), sharing == null ? null : sharing.consentTextVersion(), on,
                LocationState.of(sharing, position, endOfWork.orElse(null)), on ? endOfWork.orElse(null) : null,
                sharing == null ? null : sharing.lastSentAt(), manager == null ? null : new Named(manager.id(), manager.name()));
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }
}
