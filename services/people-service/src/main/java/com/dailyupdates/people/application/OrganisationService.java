package com.dailyupdates.people.application;

import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

import com.dailyupdates.common.mongo.Ids;
import com.dailyupdates.common.mongo.MongoTransactions;
import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.common.security.Permissions;
import com.dailyupdates.common.security.Role;
import com.dailyupdates.common.web.ApiException;
import com.dailyupdates.common.web.IfMatch;
import com.dailyupdates.people.domain.Organisation;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

@Service
public class OrganisationService {

    /** Fields left out stay as they are. */
    public record Change(String name, String timeZone, List<DayOfWeek> workingDays, LocalTime workStartsAt,
                         LocalTime workEndsAt, LocalTime reminderAt) {
    }

    private final MongoTemplate mongo;
    private final MongoTransactions transactions;
    private final PeopleEvents events;
    private final PeopleService people;

    OrganisationService(MongoTemplate mongo, MongoTransactions transactions, PeopleEvents events, PeopleService people) {
        this.mongo = mongo;
        this.transactions = transactions;
        this.events = events;
        this.people = people;
    }

    public Organisation get(CurrentPerson me) {
        Organisation organisation = mongo.findById(me.organisationId(), Organisation.class);
        if (organisation == null) {
            throw ApiException.notFound("Organisation");
        }
        return organisation;
    }

    public Organisation change(CurrentPerson me, String ifMatch, Change change) {
        if (!Permissions.canChangeOrganisation(me)) {
            throw ApiException.notAllowed("NOT_ALLOWED", "Only admins can change these settings");
        }
        return transactions.run(() -> {
            Organisation old = get(me);
            IfMatch.check(ifMatch, old.version());
            Organisation changed = new Organisation(old.id(), or(change.name(), old.name()),
                    or(change.timeZone(), old.timeZone()),
                    change.workingDays() == null ? old.workingDays() : change.workingDays().stream().distinct().sorted().toList(),
                    or(change.workStartsAt(), old.workStartsAt()), or(change.workEndsAt(), old.workEndsAt()),
                    or(change.reminderAt(), old.reminderAt()), old.version(), old.schemaVersion());
            check(changed);
            Organisation saved = mongo.save(changed);
            events.organisation(saved, me.id());
            return saved;
        });
    }

    /** Does nothing if an organisation already exists. Two copies starting together still create only one. */
    public void createFirst(String name, String adminName, String adminPhone) {
        transactions.run(() -> {
            if (mongo.exists(new Query(), Organisation.class)) {
                return;
            }
            Organisation organisation = mongo.insert(Organisation.withDefaults(Ids.next(), name));
            var admin = people.insert(organisation.id(),
                    new PeopleService.NewPerson(adminName, adminPhone, Role.ADMIN, null, null, null), List.of(), null);
            events.organisation(organisation, admin.id());
        });
    }

    private static void check(Organisation organisation) {
        try {
            ZoneId.of(organisation.timeZone());
        } catch (DateTimeException e) {
            throw ApiException.invalid("UNKNOWN_TIME_ZONE", "Use a time zone such as Asia/Kolkata");
        }
        if (organisation.workingDays().isEmpty()) {
            throw ApiException.invalid("NO_WORKING_DAYS", "Choose at least one working day");
        }
        if (!organisation.workStartsAt().isBefore(organisation.workEndsAt())) {
            throw ApiException.invalid("WORK_HOURS", "Work must start before it ends");
        }
    }

    private static <T> T or(T value, T fallback) {
        return value == null ? fallback : value;
    }
}
