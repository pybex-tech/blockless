package com.dailyupdates.common.events;

import java.time.Instant;

import tools.jackson.databind.JsonNode;

/** The JSON shape of every Kafka message. See contracts/events. */
public record EventEnvelope(
        String eventId,
        String type,
        Instant occurredAt,
        String organisationId,
        String actorId,
        JsonNode data) {
}
