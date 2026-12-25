package com.dailyupdates.calendar.application;

import com.dailyupdates.calendar.domain.HolidayList;
import com.dailyupdates.calendar.domain.PersonDays;
import com.dailyupdates.common.events.Outbox;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.events.contract.DaysOff;

import org.springframework.stereotype.Component;

@Component
class CalendarEvents {

    private final Outbox outbox;

    CalendarEvents(Outbox outbox) {
        this.outbox = outbox;
    }

    void holidays(HolidayList holidays, String actorId) {
        outbox.publish(Topics.DAY_OFF, holidays.organisationId(), "HOLIDAYS_CHANGED", holidays.organisationId(), actorId,
                new DaysOff(holidays.organisationId(), holidays.items().stream().map(HolidayList.Holiday::date).toList(), holidays.version()));
    }

    void person(PersonDays days, String actorId) {
        outbox.publish(Topics.DAY_OFF, days.personId(), "PERSON_DAYS_OFF_CHANGED", days.organisationId(), actorId,
                new DaysOff(days.personId(), days.dates(), days.version()));
    }
}
