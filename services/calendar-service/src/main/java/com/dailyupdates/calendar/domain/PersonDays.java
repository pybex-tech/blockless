package com.dailyupdates.calendar.domain;

import java.time.LocalDate;
import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * When someone is on leave, as last read from Microsoft. Only dates, never a reason or title.
 *
 * @param microsoftId their account. Null if none was found
 */
@Document("personDays")
public record PersonDays(@Id String personId, String organisationId, String microsoftId, List<LocalDate> dates,
                         @Version long version) {
}
