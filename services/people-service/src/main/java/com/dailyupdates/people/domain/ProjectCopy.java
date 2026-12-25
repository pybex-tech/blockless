package com.dailyupdates.people.domain;

import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** What this service knows about a project, from Kafka. */
@Document("projectCopies")
public record ProjectCopy(@Id String id, String organisationId, String managerId, String status,
                          List<String> memberIds, long version) {

    public boolean isActive() {
        return "ACTIVE".equals(status);
    }
}
