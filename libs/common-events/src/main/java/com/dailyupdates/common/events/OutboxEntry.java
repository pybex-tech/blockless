package com.dailyupdates.common.events;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** Field names are the ones Debezium's MongoDB outbox router expects. */
@Document("outbox")
public record OutboxEntry(
        @Id String id,
        String aggregatetype,
        String aggregateid,
        String type,
        String payload,
        Instant createdAt) {
}
