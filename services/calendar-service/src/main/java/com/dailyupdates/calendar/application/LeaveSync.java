package com.dailyupdates.calendar.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.dailyupdates.calendar.application.Microsoft.Account;
import com.dailyupdates.calendar.application.Microsoft.MicrosoftException;
import com.dailyupdates.calendar.application.Microsoft.MicrosoftException.Kind;
import com.dailyupdates.calendar.application.Microsoft.Period;
import com.dailyupdates.calendar.domain.Connection;
import com.dailyupdates.calendar.domain.Connection.Problem;
import com.dailyupdates.calendar.domain.Connection.Source;
import com.dailyupdates.calendar.domain.PersonDays;
import com.dailyupdates.common.directory.Directory;
import com.dailyupdates.common.directory.OrganisationCopy;
import com.dailyupdates.common.directory.PersonCopy;
import com.dailyupdates.common.mongo.MongoTransactions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Reads everyone's leave every 15 minutes and publishes what changed. If that fails, the days known before stay. */
@Component
class LeaveSync {

    private static final Logger log = LoggerFactory.getLogger(LeaveSync.class);
    private static final int AT_ONCE = 5;
    /** Longer than a sync takes, so nobody else starts one meanwhile. */
    private static final Duration HELD_FOR = Duration.ofMinutes(15);
    /** A phone that was offline can still send yesterday's positions. */
    private static final int DAYS_BACK = 1;
    private static final int DAYS_AHEAD = 30;
    private static final Duration SHORT_WAIT = Duration.ofMinutes(1);
    /** An approval takes a while to work everywhere at Microsoft. */
    private static final Duration NEW_FOR = Duration.ofHours(1);

    /** @param changes what to save on the connection */
    private record Result(Source outlook, Update changes) {
    }

    private final MongoTemplate mongo;
    private final MongoTransactions transactions;
    private final Microsoft microsoft;
    private final LeaveReader reader;
    private final WorkEmails workEmails;
    private final Directory directory;
    private final CalendarEvents events;
    private final Clock clock;
    private final Duration every;

    LeaveSync(MongoTemplate mongo, MongoTransactions transactions, Microsoft microsoft, LeaveReader reader, WorkEmails workEmails,
              Directory directory, CalendarEvents events, Clock clock, @Value("${app.sync-every:15m}") Duration every) {
        this.mongo = mongo;
        this.transactions = transactions;
        this.microsoft = microsoft;
        this.reader = reader;
        this.workEmails = workEmails;
        this.directory = directory;
        this.events = events;
        this.clock = clock;
        this.every = every;
    }

    /** Several copies of the service can run this at once. */
    @Scheduled(fixedDelayString = "${app.check-every:5s}")
    void syncWhatIsDue() {
        List<Connection> batch;
        do {
            batch = Stream.generate(this::takeNext).takeWhile(connection -> connection != null).limit(AT_ONCE).toList();
            try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
                batch.forEach(connection -> threads.submit(() -> sync(connection)));
            }
        } while (batch.size() == AT_ONCE);
    }

    private Connection takeNext() {
        Instant now = now();
        return mongo.findAndModify(Query.query(Criteria.where("nextSyncAt").lte(now)), Update.update("nextSyncAt", now.plus(HELD_FOR)),
                FindAndModifyOptions.options().returnNew(true), Connection.class);
    }

    private void sync(Connection connection) {
        try {
            Result result = read(connection);
            boolean refused = result.outlook() == Source.NOT_ALLOWED;
            finish(connection, result.changes().set("lastSyncAt", now()).set("failures", 0).unset("problem"),
                    refused && isNew(connection) ? shorter(SHORT_WAIT, every) : every);
        } catch (Exception e) {
            Kind kind = e instanceof MicrosoftException microsoftSays ? microsoftSays.kind() : null;
            Problem problem = kind == Kind.ACCESS_REMOVED ? Problem.ACCESS_REMOVED : kind == Kind.NOT_ALLOWED ? Problem.NOT_ALLOWED
                    : Problem.NOT_ANSWERING;
            log.warn("Could not read the leave of organisation {}: {}", connection.organisationId(), e.getMessage(), kind == null ? e : null);
            finish(connection, Update.update("problem", problem).inc("failures", 1), waitAfterFailure(connection, e));
        }
    }

    private Result read(Connection connection) {
        String organisationId = connection.organisationId();
        OrganisationCopy organisation = directory.organisation(organisationId);
        if (organisation == null) {
            throw new IllegalStateException("The organisation is not known yet");
        }
        LocalDate first = directory.today(organisationId).minusDays(DAYS_BACK);
        LocalDate last = first.plusDays(DAYS_BACK + DAYS_AHEAD);
        Instant from = first.atStartOfDay(organisation.zone()).toInstant();
        Instant to = last.plusDays(1).atStartOfDay(organisation.zone()).toInstant();

        Map<String, String> emails = workEmails.of(organisationId);
        Map<String, Account> byEmail = microsoft.accounts(connection.tenantId(), emails.values());
        Map<String, Account> accounts = emails.entrySet().stream().filter(entry -> byEmail.containsKey(entry.getValue()))
                .collect(Collectors.toMap(Map.Entry::getKey, entry -> byEmail.get(entry.getValue())));
        var outlook = reader.outlook(connection.tenantId(), List.copyOf(accounts.values()), from, to);
        var shifts = reader.shifts(connection, now(), from, to);

        Map<String, PersonDays> known = mongo.find(Query.query(Criteria.where("organisationId").is(organisationId)), PersonDays.class)
                .stream().collect(Collectors.toMap(PersonDays::personId, Function.identity()));
        Stream.concat(known.keySet().stream(), accounts.keySet().stream()).distinct().forEach(personId -> {
            Account account = accounts.get(personId);
            PersonDays old = known.get(personId);
            List<LocalDate> before = old == null ? List.of() : old.dates();
            List<LocalDate> dates = account == null ? List.of()
                    : outlook.unreadable().contains(account.address()) ? before
                    : LeaveDays.in(leave(account, outlook, shifts), organisation, first, last);
            String accountId = account == null ? null : account.id();
            if (old == null || !dates.equals(before) || !Objects.equals(accountId, old.microsoftId())) {
                save(connection, personId, accountId, dates);
            }
        });

        return new Result(outlook.source(), new Update().set("outlook", outlook.source()).set("shifts", shifts.source()).set("shiftTeams", shifts.teams())
                .set("teamsCheckedAt", shifts.teamsCheckedAt()).set("found", accounts.size())
                .set("notFound", emails.keySet().stream().filter(personId -> !accounts.containsKey(personId)).sorted().limit(200).toList())
                .set("withoutEmail", (int) mongo.count(Query.query(Criteria.where("organisationId").is(organisationId)
                        .and("status").ne("DEACTIVATED").and("_id").nin(emails.keySet())), PersonCopy.class)));
    }

    private static List<Period> leave(Account account, LeaveReader.Outlook outlook, LeaveReader.Shifts shifts) {
        List<Period> leave = new ArrayList<>(outlook.byAddress().getOrDefault(account.address(), List.of()));
        leave.addAll(shifts.byAccount().getOrDefault(account.id(), List.of()));
        return leave;
    }

    /** Saves nothing if the organisation has been disconnected since. */
    private void save(Connection connection, String personId, String accountId, List<LocalDate> dates) {
        transactions.run(() -> {
            // Also changes the connection, so MongoDB notices if it is removed at the same moment
            if (mongo.updateFirst(same(connection), new Update().inc("changes", 1), Connection.class).getMatchedCount() == 0) {
                return;
            }
            PersonCopy person = directory.person(connection.organisationId(), personId);
            PersonDays old = mongo.findById(personId, PersonDays.class);
            boolean left = person != null && person.isDeactivated();
            PersonDays saved = mongo.save(new PersonDays(personId, connection.organisationId(), left ? null : accountId,
                    left ? List.of() : dates, old == null ? 0 : old.version()));
            if (!saved.dates().equals(old == null ? List.of() : old.dates())) {
                events.person(saved, connection.connectedBy());
            }
        });
    }

    private void finish(Connection connection, Update result, Duration wait) {
        mongo.updateFirst(same(connection), result, Connection.class);
        // Unless someone asked for a new sync while this one was running
        mongo.updateFirst(same(connection).addCriteria(Criteria.where("nextSyncAt").is(connection.nextSyncAt())),
                Update.update("nextSyncAt", now().plus(wait)), Connection.class);
    }

    private static Query same(Connection connection) {
        return Query.query(Criteria.where("_id").is(connection.organisationId()).and("connectionId").is(connection.connectionId()));
    }

    private Duration waitAfterFailure(Connection connection, Exception e) {
        if (e instanceof MicrosoftException microsoftSays && microsoftSays.retryAfter() != null) {
            return microsoftSays.retryAfter();
        }
        Duration growing = SHORT_WAIT.multipliedBy(1L << Math.min(connection.failures(), 4));
        return shorter(isNew(connection) ? SHORT_WAIT : growing, every);
    }

    private boolean isNew(Connection connection) {
        return connection.connectedAt().isAfter(now().minus(NEW_FOR));
    }

    private static Duration shorter(Duration one, Duration other) {
        return one.compareTo(other) < 0 ? one : other;
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }
}
