package com.dailyupdates.notification.infrastructure;

import com.dailyupdates.common.events.EventInbox;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.events.contract.SessionEnded;
import com.dailyupdates.common.events.contract.TaskSnapshot;
import com.dailyupdates.common.events.contract.ThreadEntry;
import com.dailyupdates.notification.application.EventAlerts;
import com.dailyupdates.notification.application.PersonChanges;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Events about people arrive through common-directory, which passes them to PersonChanges. */
@Component
class EventListeners {

    private final EventInbox inbox;
    private final EventAlerts alerts;
    private final PersonChanges people;

    EventListeners(EventInbox inbox, EventAlerts alerts, PersonChanges people) {
        this.inbox = inbox;
        this.alerts = alerts;
        this.people = people;
    }

    @KafkaListener(topics = Topics.TASK)
    void onTask(ConsumerRecord<String, String> message) {
        inbox.handle(message, event -> alerts.onTask(event, inbox.data(event, TaskSnapshot.class)));
    }

    @KafkaListener(topics = Topics.THREAD)
    void onThread(ConsumerRecord<String, String> message) {
        inbox.handle(message, event -> alerts.onThread(event, inbox.data(event, ThreadEntry.class)));
    }

    @KafkaListener(topics = Topics.SESSION)
    void onSession(ConsumerRecord<String, String> message) {
        inbox.handle(message, event -> people.onSessionEnded(inbox.data(event, SessionEnded.class)));
    }
}
