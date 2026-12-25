package com.dailyupdates.location.domain;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * What one person has chosen. There is none until they first answer the consent screen.
 *
 * @param on             whether they share during work hours. Never true without consent
 * @param changedAt      when sharing was last turned on or off. Positions from before that are never used
 * @param lastRecordedAt the newest position accepted, so one sent twice counts once
 */
@Document("sharingStates")
public record Sharing(@Id String personId, String organisationId, boolean on, Instant changedAt, Choice consent,
                      String consentTextVersion, Instant consentAt, Instant lastRecordedAt, Instant lastSentAt) {

    public enum Choice {
        ALLOWED, DECLINED
    }

    public Sharing turned(boolean newOn, Instant now) {
        return on == newOn ? this : new Sharing(personId, organisationId, newOn, now, consent, consentTextVersion, consentAt,
                lastRecordedAt, lastSentAt);
    }
}
