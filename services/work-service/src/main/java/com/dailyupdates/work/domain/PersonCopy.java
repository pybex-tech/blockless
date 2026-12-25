package com.dailyupdates.work.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** What this service knows about a person, from Kafka. */
@Document("personCopies")
public record PersonCopy(@Id String id, String organisationId, String name, String role, String managerId,
                         String status, long version) {

    public boolean canWork() {
        return !"DEACTIVATED".equals(status);
    }

    public boolean canManageProjects() {
        return canWork() && !"EMPLOYEE".equals(role);
    }
}
