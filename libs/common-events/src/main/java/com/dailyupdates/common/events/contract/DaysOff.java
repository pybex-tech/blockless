package com.dailyupdates.common.events.contract;

import java.time.LocalDate;
import java.util.List;

/**
 * Data on {@code calendar.day-off.v1}. Replaces everything known before about the same ID.
 *
 * @param id    a person for PERSON_DAYS_OFF_CHANGED, the organisation for HOLIDAYS_CHANGED
 * @param dates only whole days, and never the reason
 */
public record DaysOff(
        String id,
        List<LocalDate> dates,
        long version) {
}
