package com.dailyupdates.people.domain;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.mapping.Document;

@Document("organisations")
public record Organisation(
        @Id String id,
        String name,
        String timeZone,
        List<DayOfWeek> workingDays,
        LocalTime workStartsAt,
        LocalTime workEndsAt,
        LocalTime reminderAt,
        @Version long version,
        int schemaVersion) {

    public static Organisation withDefaults(String id, String name) {
        return new Organisation(id, name, "Asia/Kolkata",
                List.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY),
                LocalTime.of(9, 30), LocalTime.of(18, 30), LocalTime.of(10, 0), 0, 1);
    }
}
