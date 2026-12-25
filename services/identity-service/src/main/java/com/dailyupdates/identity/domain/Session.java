package com.dailyupdates.identity.domain;

import java.time.Instant;

import com.dailyupdates.common.security.Role;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** One signed-in device. Signing out deletes it. */
@Document("sessions")
public record Session(
        @Id String id,
        String personId,
        String organisationId,
        Role role,
        String deviceName,
        Instant createdAt,
        Instant lastUsedAt,
        Instant expiresAt) {
}
