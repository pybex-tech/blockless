package com.dailyupdates.updates.application;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import com.dailyupdates.common.directory.Directory;
import com.dailyupdates.common.directory.PersonCopy;
import com.dailyupdates.common.mongo.Ids;
import com.dailyupdates.common.mongo.MongoTransactions;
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

/** The updates and comments under a task. Anyone who can see the task can read and comment. */
@Service
public class ThreadService {

    private static final String COMMENT = "add-comment";

    public record NewComment(String taskId, String text, List<String> fileIds) {
    }

    public record Author(String id, String name, String role) {
    }

    /** @param status set on updates, null on comments */
    public record View(String id, Kind kind, Author person, Status status, String text, List<String> fileIds, Instant postedAt) {
    }

    private final MongoTemplate mongo;
    private final MongoTransactions transactions;
    private final Idempotency idempotency;
    private final Directory directory;
    private final Tasks tasks;
    private final Files files;
    private final ThreadEvents events;
    private final Clock clock;

    ThreadService(MongoTemplate mongo, MongoTransactions transactions, Idempotency idempotency, Directory directory,
                  Tasks tasks, Files files, ThreadEvents events, Clock clock) {
        this.mongo = mongo;
        this.transactions = transactions;
        this.idempotency = idempotency;
        this.directory = directory;
        this.tasks = tasks;
        this.files = files;
        this.events = events;
        this.clock = clock;
    }

    /** Oldest first. */
    public Page<View> list(CurrentPerson me, String taskId, String cursor, int limit) {
        tasks.visible(me, taskId);
        Criteria criteria = Criteria.where("organisationId").is(me.organisationId()).and("taskId").is(taskId);
        if (cursor != null) {
            criteria.and("_id").gt(Cursor.decode(cursor).id());
        }
        return Page.of(mongo.find(new Query(criteria).with(Sort.by("_id")).limit(limit + 1), Entry.class), limit,
                entry -> Cursor.byId(entry.id()), this::views);
    }

    public View comment(CurrentPerson me, String idempotencyKey, NewComment request) {
        return idempotency.earlier(me, COMMENT, idempotencyKey, request, View.class).orElseGet(() -> {
            TaskCopy task = tasks.writable(me, request.taskId());
            if (request.text() == null && request.fileIds().isEmpty()) {
                throw ApiException.invalid("COMMENT_EMPTY", "Write something or attach a file");
            }
            if (!request.fileIds().isEmpty()) {
                files.claim(me, Idempotency.id(me, COMMENT, idempotencyKey), task.projectId(), request.fileIds());
            }
            return idempotency.once(me, COMMENT, idempotencyKey, request, View.class, () -> {
                Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
                Entry comment = mongo.insert(new Entry(Ids.next(), me.organisationId(), task.projectId(), task.id(), me.id(),
                        Kind.COMMENT, null, request.text(), request.fileIds(), null, now, now, 1));
                events.posted(comment);
                return views(List.of(comment)).getFirst();
            });
        });
    }

    /** media-service deletes the comment's files when it hears about this. */
    public void deleteComment(CurrentPerson me, String taskId, String commentId) {
        tasks.visible(me, taskId);
        transactions.run(() -> {
            Entry comment = mongo.findById(commentId, Entry.class);
            if (comment == null || comment.kind() != Kind.COMMENT || !comment.taskId().equals(taskId)) {
                throw ApiException.notFound("Comment");
            }
            if (!Permissions.canDeleteComment(me, comment.personId())) {
                throw ApiException.notAllowed("NOT_YOUR_COMMENT", "Only the person who wrote this comment or an admin can delete it");
            }
            mongo.remove(comment);
            events.deleted(comment, me.id());
        });
    }

    private List<View> views(List<Entry> entries) {
        Map<String, PersonCopy> people = directory.people(entries.stream().map(Entry::personId).distinct().toList());
        return entries.stream().map(entry -> {
            PersonCopy person = people.get(entry.personId());
            return new View(entry.id(), entry.kind(), new Author(entry.personId(), person == null ? null : person.name(),
                    person == null ? null : person.role().name()), entry.status(), entry.text(), entry.fileIds(), entry.postedAt());
        }).toList();
    }
}
