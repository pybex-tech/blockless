package com.dailyupdates.work.infrastructure;

import java.time.Clock;

import com.dailyupdates.common.events.EventEnvelope;
import com.dailyupdates.common.events.EventInbox;
import com.dailyupdates.common.events.EventInbox.InvalidEventException;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.events.contract.OrganisationSnapshot;
import com.dailyupdates.common.events.contract.PersonSnapshot;
import com.dailyupdates.common.events.contract.ThreadEntry;
import com.dailyupdates.work.application.ProjectService;
import com.dailyupdates.work.application.TaskService;
import com.dailyupdates.work.domain.OrganisationCopy;
import com.dailyupdates.work.domain.PersonCopy;
import com.dailyupdates.work.domain.ProjectDay;
import com.dailyupdates.work.domain.Task;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
class WorkListeners {

    private final EventInbox inbox;
    private final MongoTemplate mongo;
    private final ProjectService projects;
    private final TaskService tasks;
    private final Clock clock;

    WorkListeners(EventInbox inbox, MongoTemplate mongo, ProjectService projects, TaskService tasks, Clock clock) {
        this.inbox = inbox;
        this.mongo = mongo;
        this.projects = projects;
        this.tasks = tasks;
        this.clock = clock;
    }

    @KafkaListener(topics = Topics.PERSON)
    void onPerson(ConsumerRecord<String, String> message) {
        inbox.handle(message, event -> {
            PersonSnapshot person = inbox.data(event, PersonSnapshot.class);
            PersonCopy known = mongo.findById(person.id(), PersonCopy.class);
            if (known != null && known.version() >= person.version()) {
                return;
            }
            mongo.save(new PersonCopy(person.id(), event.organisationId(), person.name(), person.role(),
                    person.managerId(), person.status(), person.version()));
            // Only the first time, so replaying old events can't bring back someone who was removed from a project
            if (known == null && person.startingProjectIds() != null && !"DEACTIVATED".equals(person.status())) {
                projects.addToStartingProjects(event.organisationId(), person.id(), person.startingProjectIds(), event.actorId());
            }
        });
    }

    @KafkaListener(topics = Topics.ORGANISATION)
    void onOrganisation(ConsumerRecord<String, String> message) {
        inbox.handle(message, event -> {
            OrganisationSnapshot organisation = inbox.data(event, OrganisationSnapshot.class);
            OrganisationCopy known = mongo.findById(organisation.id(), OrganisationCopy.class);
            if (known == null || known.version() < organisation.version()) {
                mongo.save(new OrganisationCopy(organisation.id(), organisation.timeZone(), organisation.version()));
            }
        });
    }

    @KafkaListener(topics = Topics.THREAD)
    void onThread(ConsumerRecord<String, String> message) {
        inbox.handle(message, event -> {
            ThreadEntry entry = inbox.data(event, ThreadEntry.class);
            switch (event.type()) {
                case "UPDATE_POSTED" -> applyUpdate(event, entry);
                case "COMMENT_ADDED" -> countComment(entry.taskId(), 1);
                case "COMMENT_DELETED" -> countComment(entry.taskId(), -1);
                default -> { } // a newer event type this version doesn't know
            }
        });
    }

    private void applyUpdate(EventEnvelope event, ThreadEntry update) {
        Task task = mongo.findById(update.taskId(), Task.class);
        if (task == null || !task.organisationId().equals(event.organisationId())) {
            throw new InvalidEventException("Update for unknown task " + update.taskId());
        }
        tasks.applyUpdate(task, Task.Status.valueOf(update.status()), update.workDate(), update.writtenAt(), event.actorId());
        mongo.upsert(Query.query(Criteria.where("_id").is(ProjectDay.id(task.projectId(), update.workDate()))),
                new Update().inc("updates", 1).setOnInsert("projectId", task.projectId())
                        .setOnInsert("date", update.workDate()).setOnInsert("createdAt", clock.instant()), ProjectDay.class);
    }

    /** Doesn't change the task's version, so a new comment can't make someone's edit fail. */
    private void countComment(String taskId, int change) {
        mongo.updateFirst(Query.query(Criteria.where("_id").is(taskId)), new Update().inc("commentCount", change), "tasks");
    }
}
