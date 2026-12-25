package com.dailyupdates.identity.domain;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** Only the hash is stored. A used token is kept so that a second use can be spotted. */
@Document("refreshTokens")
public record RefreshToken(@Id String hash, String sessionId, Instant usedAt, Instant expiresAt) {
}
