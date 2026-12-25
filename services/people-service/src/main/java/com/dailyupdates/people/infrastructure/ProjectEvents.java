package com.dailyupdates.people.infrastructure;

import com.dailyupdates.common.events.EventInbox;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.events.contract.ProjectSnapshot;
import com.dailyupdates.people.domain.ProjectCopy;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
class ProjectEvents {

    private final EventInbox inbox;
    private final MongoTemplate mongo;

    ProjectEvents(EventInbox inbox, MongoTemplate mongo) {
        this.inbox = inbox;
        this.mongo = mongo;
    }

    @KafkaListener(topics = Topics.PROJECT)
    void onProject(ConsumerRecord<String, String> message) {
        inbox.handle(message, event -> {
            ProjectSnapshot project = inbox.data(event, ProjectSnapshot.class);
            ProjectCopy known = mongo.findById(project.id(), ProjectCopy.class);
            if (known == null || known.version() < project.version()) {
                mongo.save(new ProjectCopy(project.id(), event.organisationId(), project.managerId(), project.status(),
                        project.memberIds(), project.version()));
            }
        });
    }
}
