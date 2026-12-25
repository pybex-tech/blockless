package com.dailyupdates.calendar.application;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import com.dailyupdates.calendar.application.Microsoft.Period;
import com.dailyupdates.common.directory.OrganisationCopy;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LeaveDaysTest {

    // In India, a day starts at 18:30 UTC the evening before. Work is from 04:00 to 13:00 UTC
    private static final OrganisationCopy PUNE = new OrganisationCopy("o", "Pune", "Asia/Kolkata", List.of(DayOfWeek.values()),
            LocalTime.of(9, 30), LocalTime.of(18, 30), LocalTime.of(10, 0), 1);
    private static final LocalDate MON = LocalDate.of(2027, 1, 4), TUE = MON.plusDays(1), WED = MON.plusDays(2), SUN = MON.plusDays(6);

    @Test
    void aWholeDayInTheOrganisationsOwnTimeZone() {
        assertThat(days(period("2027-01-03T18:30", "2027-01-04T18:30"))).containsExactly(MON);
        assertThat(days(period("2027-01-04T00:00", "2027-01-05T00:00"))).containsExactly(MON); // set in London, still covers work in Pune
        assertThat(days(period("2027-01-04T04:00", "2027-01-04T13:00"))).containsExactly(MON); // exactly the work hours
    }

    @Test
    void severalDaysAlsoWhenTheyBeganEarlier() {
        assertThat(days(period("2026-12-20T18:30", "2027-01-06T18:30"))).containsExactly(MON, TUE, WED);
        assertThat(days(period("2026-12-01T00:00", "2027-06-01T00:00"))).hasSize(7).startsWith(MON).endsWith(SUN);
    }

    @Test
    void partOfADayIsAWorkingDay() {
        assertThat(days(period("2027-01-04T04:00", "2027-01-04T08:30"))).isEmpty(); // the morning
        assertThat(days(period("2027-01-04T04:01", "2027-01-04T13:00"))).isEmpty();
        assertThat(days()).isEmpty();
    }

    @Test
    void entriesThatTouchOrOverlapAddUpInAnyOrder() {
        assertThat(days(period("2027-01-04T08:30", "2027-01-04T13:00"), period("2027-01-04T03:00", "2027-01-04T08:30"))).containsExactly(MON);
        assertThat(days(period("2027-01-04T03:00", "2027-01-04T12:00"), period("2027-01-04T04:30", "2027-01-04T05:00"),
                period("2027-01-04T11:00", "2027-01-04T13:00"))).containsExactly(MON);
        assertThat(days(period("2027-01-04T03:00", "2027-01-04T08:00"), period("2027-01-04T08:30", "2027-01-04T13:00"))).isEmpty(); // a gap
    }

    private static List<LocalDate> days(Period... periods) {
        return LeaveDays.in(List.of(periods), PUNE, MON, SUN);
    }

    private static Period period(String start, String end) {
        return new Period(Instant.parse(start + ":00Z"), Instant.parse(end + ":00Z"));
    }
}
