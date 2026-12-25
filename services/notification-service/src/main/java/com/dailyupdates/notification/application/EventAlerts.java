package com.dailyupdates.notification.application;

import java.time.Clock;
import java.time.Duration;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

import com.dailyupdates.common.directory.Directory;
import com.dailyupdates.common.directory.PersonCopy;
import com.dailyupdates.common.directory.ProjectCopy;
import com.dailyupdates.common.events.EventEnvelope;
import com.dailyupdates.common.events.contract.TaskSnapshot;
import com.dailyupdates.common.events.contract.ThreadEntry;
import com.dailyupdates.notification.application.Alerts.Alert;
import com.dailyupdates.notification.domain.TaskCopy;
import com.dailyupdates.notification.domain.Topic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

/** Decides who hears about what. Each method runs inside the transaction that handles the event. */
@Service
public class EventAlerts {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH);

    private final MongoTemplate mongo;
    private final Directory directory;
    private final Alerts alerts;
    private final Clock clock;
    private final Duration alertWithin;

    /** @param alertWithin a new service reads old events too, and must not alert people about last month */
    EventAlerts(MongoTemplate mongo, Directory directory, Alerts alerts, Clock clock,
                @Value("${app.alert-within:24h}") Duration alertWithin) {
        this.mongo = mongo;
        this.directory = directory;
        this.alerts = alerts;
        this.clock = clock;
        this.alertWithin = alertWithin;
    }

    public boolean isRecent(EventEnvelope event) {
        return event.occurredAt().isAfter(clock.instant().minus(alertWithin));
    }

    public void onTask(EventEnvelope event, TaskSnapshot snapshot) {
        TaskCopy known = mongo.findById(snapshot.id(), TaskCopy.class);
        TaskCopy task = new TaskCopy(snapshot.id(), event.organisationId(), snapshot.projectId(), snapshot.name(),
                snapshot.creatorId(), snapshot.assigneeId(), snapshot.status(), snapshot.dueDate(), snapshot.version(),
                known == null ? Set.of() : known.participantIds(), known == null ? null : known.lastUpdateDate());
        if (known == null || known.version() < task.version()) {
            mongo.save(task);
        }
        if (!isRecent(event)) {
            return;
        }
        switch (event.type()) {
            case "TASK_CREATED" -> alert(event, task, Topic.TASKS, "gave you a task", task.name(), List.of(task.assigneeId()));
            case "TASK_ASSIGNED" -> {
                alert(event, task, Topic.TASKS, "gave you a task", task.name(), List.of(task.assigneeId()));
                if (snapshot.previousAssigneeId() != null) {
                    PersonCopy assignee = directory.person(event.organisationId(), task.assigneeId());
                    alert(event, task, Topic.TASKS, "gave your task to " + (assignee == null ? "someone else" : assignee.name()),
                            task.name(), List.of(snapshot.previousAssigneeId()));
                }
            }
            case "TASK_DUE_DATE_CHANGED" -> alert(event, task, Topic.TASKS, "changed a due date",
                    task.name() + " is now due " + DATE.format(task.dueDate()), List.of(task.assigneeId()));
            default -> { } // other changes aren't worth an alert
        }
    }

    public void onThread(EventEnvelope event, ThreadEntry entry) {
        if (event.type().equals("COMMENT_DELETED")) {
            alerts.withdraw(entry.entryId());
            return;
        }
        TaskCopy task = mongo.findById(entry.taskId(), TaskCopy.class);
        if (task == null) { // tasks come through another topic, which may be a moment behind. Kafka will try again
            throw new IllegalStateException("Task " + entry.taskId() + " is not known yet");
        }
        Update change = new Update().addToSet("participantIds", event.actorId());
        if (entry.workDate() != null && (task.lastUpdateDate() == null || entry.workDate().isAfter(task.lastUpdateDate()))) {
            change.set("lastUpdateDate", entry.workDate());
        }
        mongo.updateFirst(Query.query(Criteria.where("_id").is(task.id())), change, TaskCopy.class);
        if (!isRecent(event)) {
            return;
        }
        Stream<String> onTheTask = Stream.concat(Stream.of(task.assigneeId(), task.creatorId()), task.participantIds().stream());
        if (event.type().equals("UPDATE_POSTED")) {
            boolean blocked = "BLOCKED".equals(entry.status());
            String body = entry.text() == null ? task.name() : task.name() + ": " + entry.text();
            alert(event, entry, task, Topic.UPDATES, title(entry.status()), body, blocked,
                    Stream.concat(managers(event, task), onTheTask).toList());
        } else if (event.type().equals("COMMENT_ADDED")) {
            String body = entry.text() == null ? "Sent a file" : entry.text();
            alert(event, entry, task, Topic.COMMENTS, "commented on your task", body, true, List.of(task.assigneeId()));
            alert(event, entry, task, Topic.COMMENTS, "commented on " + task.name(), body, true,
                    onTheTask.filter(id -> !id.equals(task.assigneeId())).toList());
        }
    }

    private static String title(String status) {
        return switch (status) {
            case "BLOCKED" -> "is blocked";
            case "COMPLETED" -> "finished a task";
            default -> "posted an update";
        };
    }

    /** Whoever the author reports to, and whoever runs the project. */
    private Stream<String> managers(EventEnvelope event, TaskCopy task) {
        PersonCopy author = directory.person(event.organisationId(), event.actorId());
        return Stream.of(author == null ? null : author.managerId(), project(task).managerId()).filter(Objects::nonNull);
    }

    private void alert(EventEnvelope event, TaskCopy task, Topic topic, String title, String body, Collection<String> personIds) {
        send(new Alert(topic, event.organisationId(), event.actorId(), title, body, task, null, true), task, personIds);
    }

    private void alert(EventEnvelope event, ThreadEntry entry, TaskCopy task, Topic topic, String title, String body, boolean push,
                       Collection<String> personIds) {
        send(new Alert(topic, event.organisationId(), event.actorId(), title, body, task, entry.entryId(), push), task, personIds);
    }

    /** Leaves out anyone who has left the project since, because alerts show what was written there. */
    private void send(Alert alert, TaskCopy task, Collection<String> personIds) {
        ProjectCopy project = project(task);
        Map<String, PersonCopy> people = directory.people(personIds);
        alerts.send(alert, personIds.stream()
                .filter(id -> people.containsKey(id) && directory.canSee(people.get(id), project)).toList());
    }

    private ProjectCopy project(TaskCopy task) {
        ProjectCopy project = directory.projects(List.of(task.projectId())).get(task.projectId());
        if (project == null) {
            throw new IllegalStateException("Project " + task.projectId() + " is not known yet"); // Kafka will try again
        }
        return project;
    }
}
