package com.dailyupdates.dashboard.infrastructure;

import com.dailyupdates.common.events.EventEnvelope;
import com.dailyupdates.common.events.EventInbox;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.events.contract.TaskSnapshot;
import com.dailyupdates.common.events.contract.ThreadEntry;
import com.dailyupdates.dashboard.domain.DayPost;
import com.dailyupdates.dashboard.domain.TaskCopy;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Tasks and updates arrive on different topics, in any order. They are kept apart and combined when read,
 * so neither has to wait for the other.
 */
@Component
class EventListeners {

    private final EventInbox inbox;
    private final MongoTemplate mongo;

    EventListeners(EventInbox inbox, MongoTemplate mongo) {
        this.inbox = inbox;
        this.mongo = mongo;
    }

    @KafkaListener(topics = Topics.TASK)
    void onTask(ConsumerRecord<String, String> message) {
        inbox.handle(message, event -> {
            TaskSnapshot task = inbox.data(event, TaskSnapshot.class);
            TaskCopy known = mongo.findById(task.id(), TaskCopy.class);
            if (known == null || known.version() < task.version()) {
                mongo.save(new TaskCopy(task.id(), event.organisationId(), task.projectId(), task.name(), task.assigneeId(),
                        task.status(), task.dueDate(), task.version()));
            }
        });
    }

    @KafkaListener(topics = Topics.THREAD)
    void onThread(ConsumerRecord<String, String> message) {
        inbox.handle(message, event -> {
            if (event.type().equals("UPDATE_POSTED")) {
                keepLatest(event, inbox.data(event, ThreadEntry.class));
            }
        });
    }

    /** An update written earlier can arrive later, from a phone that was offline. work-service ignores those too. */
    private void keepLatest(EventEnvelope event, ThreadEntry update) {
        String id = DayPost.id(event.actorId(), update.workDate(), update.taskId());
        DayPost known = mongo.findById(id, DayPost.class);
        if (known == null || update.writtenAt().isAfter(known.writtenAt())) {
            mongo.save(new DayPost(id, event.organisationId(), event.actorId(), update.workDate(), update.taskId(), update.projectId(),
                    update.entryId(), update.status(), update.text(), update.writtenAt(), event.occurredAt()));
        }
    }
}
