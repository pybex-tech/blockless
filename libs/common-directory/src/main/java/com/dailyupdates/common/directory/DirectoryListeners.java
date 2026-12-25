package com.dailyupdates.common.directory;

import com.dailyupdates.common.events.EventInbox;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.events.contract.OrganisationSnapshot;
import com.dailyupdates.common.events.contract.PersonSnapshot;
import com.dailyupdates.common.events.contract.ProjectSnapshot;
import com.dailyupdates.common.security.Role;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.kafka.annotation.KafkaListener;

/** Keeps the copies up to date. An event older than the copy is ignored, so replaying a topic does no harm. */
class DirectoryListeners {

    private final EventInbox inbox;
    private final MongoTemplate mongo;
    private final ObjectProvider<PersonEventHandler> personEvents;

    DirectoryListeners(EventInbox inbox, MongoTemplate mongo, ObjectProvider<PersonEventHandler> personEvents) {
        this.inbox = inbox;
        this.mongo = mongo;
        this.personEvents = personEvents;
    }

    @KafkaListener(topics = Topics.PERSON)
    void onPerson(ConsumerRecord<String, String> message) {
        inbox.handle(message, event -> {
            PersonSnapshot data = inbox.data(event, PersonSnapshot.class);
            PersonCopy person = mongo.findById(data.id(), PersonCopy.class);
            if (person == null || person.version() < data.version()) {
                person = mongo.save(new PersonCopy(data.id(), event.organisationId(), data.name(), Role.valueOf(data.role()),
                        data.managerId(), data.status(), data.version()));
            }
            for (PersonEventHandler handler : personEvents) {
                handler.handle(event, person);
            }
        });
    }

    @KafkaListener(topics = Topics.PROJECT)
    void onProject(ConsumerRecord<String, String> message) {
        inbox.handle(message, event -> {
            ProjectSnapshot data = inbox.data(event, ProjectSnapshot.class);
            ProjectCopy known = mongo.findById(data.id(), ProjectCopy.class);
            if (known == null || known.version() < data.version()) {
                mongo.save(new ProjectCopy(data.id(), event.organisationId(), data.name(), data.managerId(), data.status(),
                        data.memberIds(), data.version()));
            }
        });
    }

    @KafkaListener(topics = Topics.ORGANISATION)
    void onOrganisation(ConsumerRecord<String, String> message) {
        inbox.handle(message, event -> {
            OrganisationSnapshot data = inbox.data(event, OrganisationSnapshot.class);
            OrganisationCopy known = mongo.findById(data.id(), OrganisationCopy.class);
            if (known == null || known.version() < data.version()) {
                mongo.save(new OrganisationCopy(data.id(), data.name(), data.timeZone(), data.workingDays(),
                        data.workStartsAt(), data.workEndsAt(), data.reminderAt(), data.version()));
            }
        });
    }
}
