package com.dailyupdates.common.events;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import com.dailyupdates.common.mongo.Ids;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/** Saves an event next to the data it describes. Debezium then publishes it to Kafka. */
public class Outbox {

    private final MongoTemplate mongo;
    private final JsonMapper json;
    private final Clock clock;

    public Outbox(MongoTemplate mongo, JsonMapper json, Clock clock) {
        this.mongo = mongo;
        this.json = json;
        this.clock = clock;
    }

    public void publish(String topic, String key, String type, String organisationId, String actorId, Object data) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Events must be saved in the same transaction as the change they describe");
        }
        String eventId = Ids.next();
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        EventEnvelope event = new EventEnvelope(eventId, type, now, organisationId, actorId, json.valueToTree(data));
        mongo.insert(new OutboxEntry(eventId, topic, key, type, json.writeValueAsString(event), now));
    }
}
