package com.dailyupdates.common.events;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

@Document("processedEvents")
record ProcessedEvent(@Id String id, Instant processedAt) {
}
