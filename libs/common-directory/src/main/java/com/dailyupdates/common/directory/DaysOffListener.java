package com.dailyupdates.common.directory;

import com.dailyupdates.common.events.EventInbox;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.events.contract.DaysOff;
import org.apache.kafka.clients.consumer.ConsumerRecord;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.kafka.annotation.KafkaListener;

class DaysOffListener {

    private final EventInbox inbox;
    private final MongoTemplate mongo;

    DaysOffListener(EventInbox inbox, MongoTemplate mongo) {
        this.inbox = inbox;
        this.mongo = mongo;
    }

    @KafkaListener(topics = Topics.DAY_OFF)
    void onDaysOff(ConsumerRecord<String, String> message) {
        inbox.handle(message, event -> {
            DaysOff data = inbox.data(event, DaysOff.class);
            DaysOffCopy known = mongo.findById(data.id(), DaysOffCopy.class);
            if (known == null || known.version() < data.version()) {
                mongo.save(new DaysOffCopy(data.id(), data.dates(), data.version()));
            }
        });
    }
}
