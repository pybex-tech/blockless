package com.dailyupdates.updates.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** What this service knows about a task, from Kafka. */
@Document("taskCopies")
public record TaskCopy(@Id String id, String organisationId, String projectId, String name, String assigneeId,
                       String status, long version) {

    public boolean isCancelled() {
        return "CANCELLED".equals(status);
    }
}
