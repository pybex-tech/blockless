package com.dailyupdates.updates.infrastructure;

import com.dailyupdates.common.events.EventInbox;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.events.contract.TaskSnapshot;
import com.dailyupdates.updates.domain.TaskCopy;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
class TaskListener {

    private final EventInbox inbox;
    private final MongoTemplate mongo;

    TaskListener(EventInbox inbox, MongoTemplate mongo) {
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
                        task.status(), task.version()));
            }
        });
    }
}
