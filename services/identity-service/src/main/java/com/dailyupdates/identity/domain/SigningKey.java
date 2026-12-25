package com.dailyupdates.identity.domain;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

@Document("signingKeys")
public record SigningKey(@Id String id, String encryptedKey, Instant createdAt, Instant expiresAt) {
}
