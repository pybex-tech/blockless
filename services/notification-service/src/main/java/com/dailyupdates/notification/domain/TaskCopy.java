package com.dailyupdates.notification.domain;

import java.time.LocalDate;
import java.util.Set;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * What this service knows about a task, from Kafka.
 *
 * @param participantIds everyone who has posted under it
 * @param lastUpdateDate the latest working day with an update
 */
@Document("taskCopies")
public record TaskCopy(@Id String id, String organisationId, String projectId, String name, String creatorId,
                       String assigneeId, String status, LocalDate dueDate, long version, Set<String> participantIds,
                       LocalDate lastUpdateDate) {
}
