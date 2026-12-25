package com.dailyupdates.common.directory;

import java.time.LocalDate;
import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** What a service knows about someone's leave or, under the organisation's ID, about company holidays. From Kafka. */
@Document("daysOffCopies")
public record DaysOffCopy(@Id String id, List<LocalDate> dates, long version) {
}
