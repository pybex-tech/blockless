package com.dailyupdates.calendar.application;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.UnaryOperator;

import com.dailyupdates.calendar.domain.HolidayList;
import com.dailyupdates.calendar.domain.HolidayList.Holiday;
import com.dailyupdates.common.directory.Directory;
import com.dailyupdates.common.mongo.MongoTransactions;
import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.common.security.Permissions;
import com.dailyupdates.common.web.ApiException;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/** Company holidays, kept by an admin. Nobody works on them. */
@Service
public class Holidays {

    private static final int YEARS_AHEAD = 2;

    private final MongoTemplate mongo;
    private final MongoTransactions transactions;
    private final CalendarEvents events;
    private final Directory directory;

    Holidays(MongoTemplate mongo, MongoTransactions transactions, CalendarEvents events, Directory directory) {
        this.mongo = mongo;
        this.transactions = transactions;
        this.events = events;
        this.directory = directory;
    }

    /** @param year null means this year */
    public List<Holiday> list(CurrentPerson me, Integer year) {
        int wanted = year == null ? directory.today(me.organisationId()).getYear() : year;
        return known(me).items().stream().filter(holiday -> holiday.date().getYear() == wanted).toList();
    }

    /** Adds a holiday, or renames the one on that day. */
    public Holiday set(CurrentPerson me, LocalDate date, String name) {
        LocalDate today = directory.today(me.organisationId());
        if (date.getYear() < today.getYear() || date.getYear() > today.getYear() + YEARS_AHEAD) {
            throw ApiException.invalid("DATE_OUT_OF_RANGE", "Choose a day this year or in the next " + YEARS_AHEAD);
        }
        Holiday holiday = new Holiday(date, name.strip());
        change(me, items -> {
            items.removeIf(known -> known.date().equals(date));
            items.add(holiday);
            return items;
        });
        return holiday;
    }

    public void remove(CurrentPerson me, LocalDate date) {
        change(me, items -> {
            if (!items.removeIf(known -> known.date().equals(date))) {
                throw ApiException.notFound("Holiday");
            }
            return items;
        });
    }

    private void change(CurrentPerson me, UnaryOperator<List<Holiday>> change) {
        if (!Permissions.canChangeCalendar(me)) {
            throw ApiException.notAllowed("NOT_ALLOWED", "Only admins can change holidays");
        }
        transactions.run(() -> {
            HolidayList old = known(me);
            List<Holiday> items = change.apply(new ArrayList<>(old.items()));
            items.sort(Comparator.comparing(Holiday::date));
            if (!items.equals(old.items())) {
                events.holidays(mongo.save(new HolidayList(old.organisationId(), items, old.version())), me.id());
            }
        });
    }

    private HolidayList known(CurrentPerson me) {
        HolidayList saved = mongo.findById(me.organisationId(), HolidayList.class);
        return saved == null ? new HolidayList(me.organisationId(), List.of(), 0) : saved;
    }
}
