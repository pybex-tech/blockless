package com.dailyupdates.common.directory;

import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** What a service knows about a project, from Kafka. */
@Document("projectCopies")
public record ProjectCopy(@Id String id, String organisationId, String name, String managerId, String status,
                          List<String> memberIds, long version) {

    public boolean isArchived() {
        return "ARCHIVED".equals(status);
    }
}
