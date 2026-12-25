package com.dailyupdates.dashboard.domain;

import java.time.Instant;
import java.time.LocalDate;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** The latest update one person posted on one task on one working day. */
@Document("dayPosts")
public record DayPost(@Id String id, String organisationId, String personId, LocalDate workDate, String taskId, String projectId,
                      String updateId, String status, String note, Instant writtenAt, Instant postedAt) {

    public static String id(String personId, LocalDate workDate, String taskId) {
        return personId + ":" + workDate + ":" + taskId;
    }
}
