package com.dailyupdates.location.domain;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** Proof of what someone chose, when, and which text they were shown. Never changed or deleted. */
@Document("consentRecords")
public record ConsentRecord(@Id String id, String organisationId, String personId, Sharing.Choice choice, String textVersion, Instant at) {
}
