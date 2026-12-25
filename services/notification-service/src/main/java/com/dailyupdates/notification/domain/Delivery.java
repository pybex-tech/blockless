package com.dailyupdates.notification.domain;

import java.time.Instant;
import java.util.Map;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * A push message, Teams alert or invitation still to be sent. Saved together with whatever caused it, and removed once sent, so a
 * crash can't lose it. It may be sent twice if the service stops at the wrong moment.
 *
 * @param device        the device to push to. Only for PUSH
 * @param nextAttemptAt also keeps other copies of the service away while one is sending it
 */
@Document("deliveries")
public record Delivery(
        @Id String id,
        Kind kind,
        String organisationId,
        String personId,
        String device,
        String notificationId,
        String title,
        String body,
        Map<String, String> data,
        int attempts,
        Instant nextAttemptAt,
        Instant expiresAt) {

    public enum Kind {
        PUSH, INVITE, TEAMS
    }
}
