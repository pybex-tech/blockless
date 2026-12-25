package com.dailyupdates.work.domain;

import java.time.LocalDate;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** How many updates a project got on one day. */
@Document("projectDays")
public record ProjectDay(@Id String id, String projectId, LocalDate date, int updates) {

    public static String id(String projectId, LocalDate date) {
        return projectId + ":" + date;
    }
}
