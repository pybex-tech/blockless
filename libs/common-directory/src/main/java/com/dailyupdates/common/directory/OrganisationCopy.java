package com.dailyupdates.common.directory;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** What a service knows about an organisation, from Kafka. */
@Document("organisationCopies")
public record OrganisationCopy(@Id String id, String name, String timeZone, List<DayOfWeek> workingDays,
                               LocalTime workStartsAt, LocalTime workEndsAt, LocalTime reminderAt, long version) {

    public ZoneId zone() {
        return ZoneId.of(timeZone);
    }
}
