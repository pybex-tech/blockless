package com.dailyupdates.dashboard.domain;

import java.time.LocalDate;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** What this service knows about a task, from Kafka. */
@Document("taskCopies")
public record TaskCopy(@Id String id, String organisationId, String projectId, String name, String assigneeId,
                       String status, LocalDate dueDate, long version) {
}
