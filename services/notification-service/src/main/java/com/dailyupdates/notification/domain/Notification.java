package com.dailyupdates.notification.domain;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One alert in someone's inbox.
 *
 * @param actorId who did it. Null for the daily reminder
 * @param title   follows the actor's name if there is one, as in "gave you a task"
 * @param entryId the update or comment it is about, if any
 */
@Document("notifications")
public record Notification(
        @Id String id,
        String organisationId,
        String personId,
        Topic topic,
        String actorId,
        String title,
        String body,
        String taskId,
        String projectId,
        String entryId,
        Instant createdAt,
        Instant readAt,
        int schemaVersion) {
}
