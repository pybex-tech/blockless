package com.dailyupdates.common.events;

import java.time.Clock;
import java.time.Duration;
import java.util.function.Consumer;

import com.dailyupdates.common.mongo.MongoTransactions;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.data.mongodb.core.MongoTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Handles each event once, even when Kafka delivers it again. */
public class EventInbox {

    private final MongoTemplate mongo;
    private final MongoTransactions transactions;
    private final JsonMapper json;
    private final Clock clock;
    private final Timer delay;

    public EventInbox(MongoTemplate mongo, MongoTransactions transactions, JsonMapper json, Clock clock, MeterRegistry metrics) {
        this.mongo = mongo;
        this.transactions = transactions;
        this.json = json;
        this.clock = clock;
        this.delay = Timer.builder("events.delay").description("Time from something happening to this service knowing").register(metrics);
    }

    public void handle(ConsumerRecord<String, String> message, Consumer<EventEnvelope> handler) {
        if (message.value() == null) {
            return; // a deletion marker on a compacted topic
        }
        EventEnvelope event = json.readValue(message.value(), EventEnvelope.class);
        if (event.eventId() == null || event.type() == null || event.data() == null) {
            throw new InvalidEventException("Event on " + message.topic() + " has no eventId, type or data");
        }
        transactions.run(() -> {
            if (mongo.findById(event.eventId(), ProcessedEvent.class) != null) {
                return;
            }
            mongo.insert(new ProcessedEvent(event.eventId(), clock.instant()));
            handler.accept(event);
        });
        if (event.occurredAt() != null) {
            delay.record(Duration.between(event.occurredAt(), clock.instant()));
        }
    }

    public <T> T data(EventEnvelope event, Class<T> type) {
        return json.treeToValue(event.data(), type);
    }

    /** Retrying cannot fix a badly formed event, so it goes straight to the dead-letter topic. */
    public static class InvalidEventException extends RuntimeException {
        public InvalidEventException(String message) {
            super(message);
        }
    }
}
