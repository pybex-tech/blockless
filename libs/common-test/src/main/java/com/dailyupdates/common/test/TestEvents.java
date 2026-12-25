package com.dailyupdates.common.test;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.adapter.RecordFilterStrategy;
import tools.jackson.databind.json.JsonMapper;

/** Sends events the way other services would. Refuses ones that break the contract. */
public class TestEvents {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<String> ORGANISATIONS = ConcurrentHashMap.newKeySet();

    private final KafkaTemplate<String, String> kafka;
    private final String organisationId;

    public TestEvents(KafkaTemplate<String, String> kafka, String organisationId) {
        this.kafka = kafka;
        this.organisationId = organisationId;
        ORGANISATIONS.add(organisationId);
    }

    /** Declare this as a bean to ignore what other test runs left behind in a shared Kafka. */
    public static RecordFilterStrategy<Object, Object> onlyFromThisRun() {
        return message -> message.value() == null
                || !ORGANISATIONS.contains(JSON.readTree(message.value().toString()).path("organisationId").asString());
    }

    private record Event(String eventId, String type, Instant occurredAt, String organisationId, String actorId, Object data) {
    }

    public void send(String topic, String key, String type, String actorId, Object data) {
        send(topic, key, UUID.randomUUID().toString(), type, Instant.now(), actorId, data);
    }

    public void send(String topic, String key, String eventId, String type, Instant occurredAt, String actorId, Object data) {
        String event = JSON.writeValueAsString(new Event(eventId, type, occurredAt, organisationId, actorId, data));
        List<String> problems = EventContracts.problems(topic, event);
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException(problems + " in " + event);
        }
        kafka.send(topic, key, event).join();
    }
}
