package com.dailyupdates.identity.infrastructure;

import com.dailyupdates.common.events.EventInbox;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.events.contract.PersonSnapshot;
import com.dailyupdates.common.security.Role;
import com.dailyupdates.identity.application.Sessions;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
class PersonEvents {

    private final EventInbox inbox;
    private final Sessions sessions;

    PersonEvents(EventInbox inbox, Sessions sessions) {
        this.inbox = inbox;
        this.sessions = sessions;
    }

    @KafkaListener(topics = Topics.PERSON)
    void onPerson(ConsumerRecord<String, String> message) {
        inbox.handle(message, event -> {
            PersonSnapshot person = inbox.data(event, PersonSnapshot.class);
            if ("DEACTIVATED".equals(person.status())) {
                sessions.endAll(person.id());
            } else {
                sessions.changeRole(person.id(), Role.valueOf(person.role()));
            }
        });
    }
}
