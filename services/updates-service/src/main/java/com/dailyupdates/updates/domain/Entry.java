package com.dailyupdates.updates.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * An update or a comment under a task. They share a collection so a thread loads with one query.
 *
 * @param status   updates only
 * @param workDate the working day an update counts for. Updates only
 */
@Document("threadEntries")
public record Entry(
        @Id String id,
        String organisationId,
        String projectId,
        String taskId,
        String personId,
        Kind kind,
        Status status,
        String text,
        List<String> fileIds,
        LocalDate workDate,
        Instant writtenAt,
        Instant postedAt,
        int schemaVersion) {

    public enum Kind {
        UPDATE, COMMENT
    }

    public enum Status {
        PENDING, ON_TRACK, BLOCKED, COMPLETED
    }
}
