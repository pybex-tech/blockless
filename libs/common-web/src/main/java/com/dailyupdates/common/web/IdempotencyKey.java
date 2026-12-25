package com.dailyupdates.common.web;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

@Document("idempotencyKeys")
record IdempotencyKey(@Id String id, String requestHash, String response, Instant createdAt) {
}
