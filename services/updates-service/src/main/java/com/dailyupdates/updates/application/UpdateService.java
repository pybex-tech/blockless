package com.dailyupdates.updates.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.dailyupdates.common.directory.Directory;
import com.dailyupdates.common.directory.PersonCopy;
import com.dailyupdates.common.directory.ProjectCopy;
import com.dailyupdates.common.mongo.Ids;
import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.common.security.Permissions;
import com.dailyupdates.common.web.ApiException;
import com.dailyupdates.common.web.Cursor;
import com.dailyupdates.common.web.Idempotency;
import com.dailyupdates.common.web.Page;
import com.dailyupdates.updates.domain.Entry;
import com.dailyupdates.updates.domain.Entry.Kind;
import com.dailyupdates.updates.domain.Entry.Status;
import com.dailyupdates.updates.domain.TaskCopy;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

@Service
public class UpdateService {

    /** How long someone can be offline and still post what they wrote. */
    private static final Duration OLDEST = Duration.ofHours(48);
    /** Phone clocks are rarely exact. */
    private static final Duration CLOCK_DIFFERENCE = Duration.ofMinutes(5);
    private static final String POST = "post-update";

    public record NewUpdate(String taskId, Status status, String note, List<String> fileIds, Instant writtenAt) {
    }

    /** @param from first working day to include, may be null
     *  @param to   last working day to include, may be null */
    public record Filter(String personId, String projectId, Status status, LocalDate from, LocalDate to) {
    }

    public record Named(String id, String name) {
    }

    public record View(String id, Named task, Named project, Named person, Status status, String note, List<String> fileIds,
                       LocalDate workDate, Instant writtenAt, Instant postedAt) {
    }

    private final MongoTemplate mongo;
    private final Idempotency idempotency;
    private final Directory directory;
    private final Tasks tasks;
    private final Files files;
    private final ThreadEvents events;
    private final Clock clock;

    UpdateService(MongoTemplate mongo, Idempotency idempotency, Directory directory, Tasks tasks, Files files,
                  ThreadEvents events, Clock clock) {
        this.mongo = mongo;
        this.idempotency = idempotency;
        this.directory = directory;
        this.tasks = tasks;
        this.files = files;
        this.events = events;
        this.clock = clock;
    }

    public View post(CurrentPerson me, String idempotencyKey, NewUpdate request) {
        return idempotency.earlier(me, POST, idempotencyKey, request, View.class).orElseGet(() -> {
            // Checked before the files are attached, so a refused update leaves them free, and again when saving
            TaskCopy task = check(me, request);
            if (!request.fileIds().isEmpty()) {
                files.claim(me, Idempotency.id(me, POST, idempotencyKey), task.projectId(), request.fileIds());
            }
            return idempotency.once(me, POST, idempotencyKey, request, View.class, () -> save(me, request, check(me, request)));
        });
    }

    /** The newest working day first, and the newest update first within it. */
    public Page<View> list(CurrentPerson me, Filter filter, String cursor, int limit) {
        Criteria criteria = Criteria.where("organisationId").is(me.organisationId()).and("kind").is(Kind.UPDATE);
        limitToVisiblePeople(me, filter.personId(), criteria);
        if (filter.projectId() != null) {
            criteria.and("projectId").is(filter.projectId());
        }
        if (filter.status() != null) {
            criteria.and("status").is(filter.status());
        }
        if (filter.from() != null || filter.to() != null) {
            Criteria day = criteria.and("workDate");
            if (filter.from() != null) {
                day.gte(filter.from());
            }
            if (filter.to() != null) {
                day.lte(filter.to());
            }
        }
        Query query = new Query(cursor == null ? criteria
                : new Criteria().andOperator(criteria, Cursor.decode(cursor).before("workDate")))
                .with(Sort.by(Sort.Direction.DESC, "workDate", "_id")).limit(limit + 1);
        return Page.of(mongo.find(query, Entry.class), limit,
                update -> new Cursor(update.workDate().toString(), update.id()), this::views);
    }

    public View get(CurrentPerson me, String updateId) {
        Entry update = mongo.findById(updateId, Entry.class);
        if (update == null || update.kind() != Kind.UPDATE || !update.organisationId().equals(me.organisationId())) {
            throw ApiException.notFound("Update");
        }
        if (!update.personId().equals(me.id())) { // people can always see their own, even after leaving the project
            tasks.visible(me, update.taskId());
        }
        return views(List.of(update)).getFirst();
    }

    private TaskCopy check(CurrentPerson me, NewUpdate request) {
        TaskCopy task = tasks.writable(me, request.taskId());
        if (!Permissions.canPostUpdate(me, task.assigneeId())) {
            throw ApiException.notAllowed("NOT_YOUR_TASK", "Only the person this task is assigned to can post updates on it");
        }
        if (task.isCancelled()) {
            throw ApiException.conflict("TASK_CLOSED", "This task was cancelled");
        }
        if (request.status() == Status.BLOCKED && request.note() == null) {
            throw ApiException.invalid("NOTE_REQUIRED", "Say what is blocking this task");
        }
        if (request.writtenAt() != null) {
            Instant now = clock.instant();
            if (request.writtenAt().isAfter(now.plus(CLOCK_DIFFERENCE))) {
                throw ApiException.invalid("WRITTEN_IN_FUTURE", "This update is dated in the future. Check the phone's clock");
            }
            if (request.writtenAt().isBefore(now.minus(OLDEST))) {
                throw ApiException.invalid("TOO_OLD", "Updates can be posted up to 48 hours after they were written");
            }
        }
        return task;
    }

    private View save(CurrentPerson me, NewUpdate request, TaskCopy task) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        Instant writtenAt = request.writtenAt() == null || request.writtenAt().isAfter(now) ? now
                : request.writtenAt().truncatedTo(ChronoUnit.MILLIS);
        Entry update = mongo.insert(new Entry(Ids.next(), me.organisationId(), task.projectId(), task.id(), me.id(), Kind.UPDATE,
                request.status(), request.note(), request.fileIds(), directory.dayOf(me.organisationId(), writtenAt),
                writtenAt, now, 1));
        events.posted(update);
        return views(List.of(update)).getFirst();
    }

    private void limitToVisiblePeople(CurrentPerson me, String personId, Criteria criteria) {
        if ("me".equals(personId) || me.id().equals(personId)) {
            criteria.and("personId").is(me.id());
            return;
        }
        if (!Permissions.canSeeTeamFeed(me)) {
            throw ApiException.notAllowed("NOT_ALLOWED", "You can only list your own updates. Use personId=me");
        }
        if (me.isAdmin()) {
            if (personId != null) {
                criteria.and("personId").is(personId);
            }
            return;
        }
        List<String> team = directory.team(me);
        if (personId != null && !team.contains(personId)) {
            throw ApiException.notAllowed("NOT_YOUR_TEAM", "You can only see your own team's updates");
        }
        criteria.and("personId").in(personId == null ? team : List.of(personId));
    }

    private List<View> views(List<Entry> updates) {
        Map<String, String> taskNames = mongo.find(Query.query(Criteria.where("_id").in(ids(updates, Entry::taskId))), TaskCopy.class)
                .stream().collect(Collectors.toMap(TaskCopy::id, TaskCopy::name));
        Map<String, ProjectCopy> projects = directory.projects(ids(updates, Entry::projectId));
        Map<String, PersonCopy> people = directory.people(ids(updates, Entry::personId));
        return updates.stream().map(update -> new View(update.id(),
                new Named(update.taskId(), taskNames.get(update.taskId())),
                new Named(update.projectId(), projects.containsKey(update.projectId()) ? projects.get(update.projectId()).name() : null),
                new Named(update.personId(), people.containsKey(update.personId()) ? people.get(update.personId()).name() : null),
                update.status(), update.text(), update.fileIds(), update.workDate(), update.writtenAt(), update.postedAt())).toList();
    }

    private static List<String> ids(List<Entry> updates, Function<Entry, String> id) {
        return updates.stream().map(id).distinct().toList();
    }
}
