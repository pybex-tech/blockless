package com.dailyupdates.notification.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.dailyupdates.common.directory.Directory;
import com.dailyupdates.common.directory.OrganisationCopy;
import com.dailyupdates.common.directory.PersonCopy;
import com.dailyupdates.common.directory.ProjectCopy;
import com.dailyupdates.common.directory.WorkCalendar;
import com.dailyupdates.common.mongo.MongoTransactions;
import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.common.security.Permissions;
import com.dailyupdates.common.web.ApiException;
import com.dailyupdates.notification.application.Alerts.Alert;
import com.dailyupdates.notification.domain.ReminderLog;
import com.dailyupdates.notification.domain.TaskCopy;
import com.dailyupdates.notification.domain.Topic;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class Reminders {

    private static final Logger log = LoggerFactory.getLogger(Reminders.class);
    private static final Set<String> OPEN = Set.of("PENDING", "ON_TRACK", "BLOCKED");
    private static final Duration BETWEEN_MANUAL = Duration.ofHours(1);
    /** If the service was down for longer than this, a morning reminder no longer makes sense. */
    private static final Duration LATEST = Duration.ofHours(2);

    public record Result(int sent, int skipped) {
    }

    private final MongoTemplate mongo;
    private final MongoTransactions transactions;
    private final Directory directory;
    private final WorkCalendar calendar;
    private final Alerts alerts;
    private final Clock clock;

    Reminders(MongoTemplate mongo, MongoTransactions transactions, Directory directory, WorkCalendar calendar, Alerts alerts, Clock clock) {
        this.mongo = mongo;
        this.transactions = transactions;
        this.directory = directory;
        this.calendar = calendar;
        this.alerts = alerts;
        this.clock = clock;
    }

    /** Skips anyone on leave, or reminded in the last hour. Needs no Idempotency-Key for the same reason. */
    public Result remind(CurrentPerson me, List<String> personIds) {
        List<String> ids = personIds.stream().distinct().toList();
        for (String personId : ids) {
            PersonCopy person = directory.person(me.organisationId(), personId);
            if (person == null || person.isDeactivated() || !Permissions.canRemind(me, person.managerId())) {
                throw ApiException.notAllowed("NOT_YOUR_TEAM", "You can only remind people in your own team");
            }
        }
        LocalDate day = directory.today(me.organisationId());
        Map<String, Long> waiting = tasksToUpdate(me.organisationId(), day);
        Set<String> onLeave = calendar.onLeave(ids, day);
        int sent = (int) ids.stream().filter(personId -> !personId.equals(me.id()) && !onLeave.contains(personId))
                .filter(personId -> once("manual:" + personId, BETWEEN_MANUAL, () -> alerts.send(
                        new Alert(Topic.REMINDERS, me.organisationId(), me.id(), "reminded you to post today's update",
                                body(waiting.getOrDefault(personId, 0L)), null, null, true), List.of(personId)))).count();
        return new Result(sent, ids.size() - sent);
    }

    /** Each person is reminded once a day, however many copies of the service run this. */
    @Scheduled(fixedDelayString = "${app.daily-reminder-every:1m}")
    void sendDaily() {
        for (OrganisationCopy organisation : mongo.findAll(OrganisationCopy.class)) {
            try {
                sendDaily(organisation, clock.instant().atZone(organisation.zone()));
            } catch (RuntimeException e) {
                log.error("Could not send the daily reminder of organisation {}", organisation.id(), e);
            }
        }
    }

    private void sendDaily(OrganisationCopy organisation, ZonedDateTime now) {
        LocalDate today = now.toLocalDate();
        ZonedDateTime due = today.atTime(organisation.reminderAt()).atZone(now.getZone());
        String done = "daily:" + organisation.id() + ":" + today;
        if (now.isBefore(due) || now.isAfter(due.plus(LATEST)) || mongo.findById(done, ReminderLog.class) != null) {
            return;
        }
        Map<String, Long> waiting = tasksToUpdate(organisation.id(), today);
        Map<String, PersonCopy> people = directory.people(waiting.keySet());
        Set<String> working = calendar.working(organisation, waiting.keySet(), today);
        waiting.forEach((personId, count) -> {
            PersonCopy person = people.get(personId);
            if (person != null && !person.isDeactivated() && working.contains(personId)) {
                once("daily:" + personId + ":" + today, Duration.ofDays(1), () -> alerts.send(
                        new Alert(Topic.REMINDERS, organisation.id(), null, "Time for today's update", body(count), null, null, true),
                        List.of(personId)));
            }
        });
        mongo.save(new ReminderLog(done, clock.instant()));
    }

    /** How many open tasks each person has without an update on this day. */
    private Map<String, Long> tasksToUpdate(String organisationId, LocalDate day) {
        List<TaskCopy> tasks = mongo.find(Query.query(Criteria.where("organisationId").is(organisationId)
                .and("status").in(OPEN).and("lastUpdateDate").ne(day)), TaskCopy.class);
        Map<String, ProjectCopy> projects = directory.projects(tasks.stream().map(TaskCopy::projectId).distinct().toList());
        return tasks.stream()
                .filter(task -> projects.containsKey(task.projectId()) && !projects.get(task.projectId()).isArchived())
                .collect(Collectors.groupingBy(TaskCopy::assigneeId, Collectors.counting()));
    }

    /** Returns false, and does nothing, if this was already done recently. */
    private boolean once(String id, Duration pause, Runnable action) {
        return transactions.run(() -> {
            Instant now = clock.instant();
            ReminderLog last = mongo.findById(id, ReminderLog.class);
            if (last != null && last.sentAt().isAfter(now.minus(pause))) {
                return false;
            }
            mongo.save(new ReminderLog(id, now));
            action.run();
            return true;
        });
    }

    private static String body(long tasks) {
        return tasks == 0 ? null : tasks == 1 ? "1 task has no update yet" : tasks + " tasks have no update yet";
    }
}
