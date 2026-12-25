package com.dailyupdates.work.domain;

import java.time.Instant;
import java.time.LocalDate;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * @param lastUpdateDate the working day of the latest update, used for "needs an update today"
 * @param lastUpdateAt   when the latest update was written, so an older one that arrives late is ignored
 */
@Document("tasks")
public record Task(
        @Id String id,
        String organisationId,
        String projectId,
        String name,
        String details,
        String creatorId,
        String assigneeId,
        LocalDate dueDate,
        Status status,
        int commentCount,
        LocalDate lastUpdateDate,
        Instant lastUpdateAt,
        Instant createdAt,
        @Version long version,
        int schemaVersion) {

    public enum Status {
        PENDING, ON_TRACK, BLOCKED, COMPLETED, CANCELLED;

        public boolean isOpen() {
            return this != COMPLETED && this != CANCELLED;
        }
    }

    public Task edited(String newName, String newDetails, LocalDate newDueDate) {
        return new Task(id, organisationId, projectId, newName, newDetails, creatorId, assigneeId, newDueDate, status,
                commentCount, lastUpdateDate, lastUpdateAt, createdAt, version, schemaVersion);
    }

    public Task assignedTo(String personId) {
        return new Task(id, organisationId, projectId, name, details, creatorId, personId, dueDate, status,
                commentCount, lastUpdateDate, lastUpdateAt, createdAt, version, schemaVersion);
    }

    public Task cancelled() {
        return new Task(id, organisationId, projectId, name, details, creatorId, assigneeId, dueDate, Status.CANCELLED,
                commentCount, lastUpdateDate, lastUpdateAt, createdAt, version, schemaVersion);
    }

    public Task updated(Status newStatus, LocalDate workDate, Instant writtenAt) {
        return new Task(id, organisationId, projectId, name, details, creatorId, assigneeId, dueDate, newStatus,
                commentCount, workDate, writtenAt, createdAt, version, schemaVersion);
    }
}
