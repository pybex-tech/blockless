package com.dailyupdates.calendar.domain;

import java.time.LocalDate;
import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.mapping.Document;

/** All company holidays of one organisation, in one document, so that changes can't overtake each other. */
@Document("holidays")
public record HolidayList(@Id String organisationId, List<Holiday> items, @Version long version) {

    public record Holiday(LocalDate date, String name) {
    }
}
