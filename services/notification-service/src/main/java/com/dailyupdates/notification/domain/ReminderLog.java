package com.dailyupdates.notification.domain;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** Shows that a reminder was sent, so it isn't sent again too soon. */
@Document("reminderLogs")
public record ReminderLog(@Id String id, Instant sentAt) {
}
