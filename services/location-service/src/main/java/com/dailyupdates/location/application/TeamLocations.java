package com.dailyupdates.location.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.dailyupdates.common.directory.Directory;
import com.dailyupdates.common.directory.OrganisationCopy;
import com.dailyupdates.common.directory.PersonCopy;
import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.common.security.Permissions;
import com.dailyupdates.common.web.ApiException;
import com.dailyupdates.location.application.AreaNames.Area;
import com.dailyupdates.location.domain.Position;
import com.dailyupdates.location.domain.Sharing;
import jakarta.annotation.PreDestroy;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

/** What managers and admins see. Every look at someone's position is written down first. */
@Service
public class TeamLocations {

    /** Each name costs money, and nobody reads the names of hundreds of people. A larger list shows only the map. */
    static final int MOST_NAMES = 50;
    /** Names still missing after this appear when the app next refreshes. */
    private static final Duration WAIT_FOR_NAMES = Duration.ofSeconds(2);

    /** @param changedAt when they turned sharing off. Only for OFF, and null if they never allowed it */
    public record PersonLocation(String id, String name, LocationState state, String area, String city, Double lat, Double lng,
                                 Double accuracyMetres, Instant updatedAt, Instant changedAt) {
        @Override
        public String toString() {
            return "PersonLocation[hidden]";
        }
    }

    public record Team(int sharing, int total, List<PersonLocation> people) {
    }

    private final MongoTemplate mongo;
    private final Directory directory;
    private final WorkHours workHours;
    private final LivePositions live;
    private final AreaNames names;
    private final Clock clock;
    private final ExecutorService lookups = Executors.newFixedThreadPool(10, Thread.ofVirtual().name("area-name-", 0).factory());

    TeamLocations(MongoTemplate mongo, Directory directory, WorkHours workHours, LivePositions live, AreaNames names, Clock clock) {
        this.mongo = mongo;
        this.directory = directory;
        this.workHours = workHours;
        this.live = live;
        this.names = names;
        this.clock = clock;
    }

    public Team team(CurrentPerson me, String projectId) {
        if (!Permissions.canSeeTeamLocation(me)) {
            throw ApiException.notAllowed("NOT_ALLOWED", "Only managers and admins can see where the team is");
        }
        List<PersonLocation> people = locate(me, directory.team(me, projectId));
        return new Team((int) people.stream().filter(person -> person.state() == LocationState.SHARING).count(), people.size(), people);
    }

    public PersonLocation person(CurrentPerson me, String personId) {
        PersonCopy person = directory.person(me.organisationId(), personId);
        if (person == null || person.isDeactivated() || !Permissions.canSeeLocation(me, person.id(), person.managerId())) {
            throw ApiException.notFound("Person");
        }
        return locate(me, List.of(person)).getFirst();
    }

    private List<PersonLocation> locate(CurrentPerson me, List<PersonCopy> people) {
        Instant now = clock.instant();
        OrganisationCopy organisation = directory.organisation(me.organisationId());
        List<String> ids = people.stream().map(PersonCopy::id).toList();
        Map<String, Instant> endOfWork = workHours.endOfWork(organisation, ids, now);
        Map<String, Position> positions = live.find(endOfWork.keySet());
        // Read after the positions, so someone who has just turned sharing off is never shown
        Map<String, Sharing> choices = mongo.find(Query.query(Criteria.where("_id").in(ids)), Sharing.class).stream()
                .collect(Collectors.toMap(Sharing::personId, Function.identity()));
        Map<String, LocationState> states = new HashMap<>();
        ids.forEach(id -> states.put(id, LocationState.of(choices.get(id), positions.get(id), endOfWork.get(id))));
        positions.keySet().removeIf(id -> states.get(id) != LocationState.SHARING);

        recordView(me, positions.keySet(), now);
        Map<String, Area> areas = positions.size() > MOST_NAMES ? Map.of() : areas(positions.values(), endOfWork, now);
        return people.stream().sorted(Comparator.comparing(PersonCopy::name, String.CASE_INSENSITIVE_ORDER).thenComparing(PersonCopy::id))
                .map(person -> view(person, states.get(person.id()), positions.get(person.id()), areas.get(person.id()), choices.get(person.id())))
                .toList();
    }

    private static PersonLocation view(PersonCopy person, LocationState state, Position position, Area area, Sharing choice) {
        if (position == null) {
            return new PersonLocation(person.id(), person.name(), state, null, null, null, null, null, null,
                    state == LocationState.OFF && choice != null ? choice.changedAt() : null);
        }
        return new PersonLocation(person.id(), person.name(), state, area == null ? null : area.area(), area == null ? null : area.city(),
                position.lat(), position.lng(), position.accuracyMetres(), position.recordedAt(), null);
    }

    /** One entry per viewer and hour, because the map refreshes every 30 seconds. Looking at yourself isn't recorded. */
    private void recordView(CurrentPerson me, Collection<String> personIds, Instant now) {
        Object[] seen = personIds.stream().filter(id -> !id.equals(me.id())).toArray();
        if (seen.length == 0) {
            return;
        }
        Instant hour = now.truncatedTo(ChronoUnit.HOURS);
        mongo.upsert(Query.query(Criteria.where("_id").is(me.id() + ":" + hour)),
                new Update().setOnInsert("organisationId", me.organisationId()).setOnInsert("viewerId", me.id())
                        .addToSet("personIds").each(seen).inc("views", 1).min("firstAt", now).max("lastAt", now), "accessLogs");
    }

    private Map<String, Area> areas(Collection<Position> positions, Map<String, Instant> endOfWork, Instant now) {
        Map<String, Area> areas = new HashMap<>(live.areas(positions));
        List<Position> missing = positions.stream().filter(position -> !areas.containsKey(position.personId())).toList();
        List<Callable<Void>> searches = missing.stream().<Callable<Void>>map(position -> () -> {
            names.find(position.lat(), position.lng()).ifPresent(area ->
                    live.saveArea(position, area, Duration.between(now, endOfWork.get(position.personId())).plusSeconds(1)));
            return null;
        }).toList();
        if (!searches.isEmpty()) {
            try {
                lookups.invokeAll(searches, WAIT_FOR_NAMES.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            areas.putAll(live.areas(missing));
        }
        return areas;
    }

    @PreDestroy
    void stop() {
        lookups.shutdownNow();
    }
}
