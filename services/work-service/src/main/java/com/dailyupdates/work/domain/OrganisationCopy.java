package com.dailyupdates.work.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** What this service knows about an organisation, from Kafka. */
@Document("organisationCopies")
public record OrganisationCopy(@Id String id, String timeZone, long version) {
}
