package com.dailyupdates.notification.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.dailyupdates.common.directory.Directory;
import com.dailyupdates.common.mongo.Ids;
import com.dailyupdates.notification.domain.Delivery;
import com.dailyupdates.notification.domain.Device;
import com.dailyupdates.notification.domain.Notification;
import com.dailyupdates.notification.domain.Preferences;
import com.dailyupdates.notification.domain.TaskCopy;
import com.dailyupdates.notification.domain.Topic;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;

/** Puts alerts in people's inboxes, and queues push messages. Must run inside a transaction. */
@Component
class Alerts {

    /** Old news isn't worth a buzz. */
    private static final Duration PUSH_WITHIN = Duration.ofHours(6);
    private static final int LONGEST_BODY = 200;

    /** @param task    may be null
     *  @param entryId may be null */
    record Alert(Topic topic, String organisationId, String actorId, String title, String body, TaskCopy task, String entryId,
                 boolean push) {
    }

    private final MongoTemplate mongo;
    private final Directory directory;
    private final Clock clock;

    Alerts(MongoTemplate mongo, Directory directory, Clock clock) {
        this.mongo = mongo;
        this.directory = directory;
        this.clock = clock;
    }

    /** Nobody is alerted about their own action. */
    void send(Alert alert, Collection<String> personIds) {
        String actorName = alert.actorId() == null ? null
                : directory.people(List.of(alert.actorId())).values().stream().map(person -> person.name()).findFirst().orElse("Someone");
        personIds.stream().filter(Objects::nonNull).distinct().filter(id -> !id.equals(alert.actorId()))
                .forEach(personId -> send(alert, actorName, personId));
    }

    private void send(Alert alert, String actorName, String personId) {
        Instant now = clock.instant();
        TaskCopy task = alert.task();
        String body = shorten(alert.body());
        Notification notification = mongo.insert(new Notification(Ids.next(), alert.organisationId(), personId, alert.topic(),
                alert.actorId(), alert.title(), body, task == null ? null : task.id(), task == null ? null : task.projectId(),
                alert.entryId(), now, null, 1));
        Preferences preferences = preferences(personId);
        if (!alert.push() || !preferences.wants(alert.topic())) {
            return;
        }
        Map<String, String> data = task == null
                ? Map.of("notificationId", notification.id(), "topic", alert.topic().name())
                : Map.of("notificationId", notification.id(), "topic", alert.topic().name(), "taskId", task.id());
        String title = actorName == null ? alert.title() : actorName + " " + alert.title();
        if (preferences.wantsTeams()) {
            mongo.insert(new Delivery(Ids.next(), Delivery.Kind.TEAMS, alert.organisationId(), personId, null, notification.id(),
                    title, body, data, 0, now, now.plus(PUSH_WITHIN)));
        }
        for (Device device : mongo.find(Query.query(Criteria.where("personId").is(personId)), Device.class)) {
            mongo.insert(new Delivery(Ids.next(), Delivery.Kind.PUSH, alert.organisationId(), personId, device.id(), notification.id(),
                    title, body, data, 0, now, now.plus(PUSH_WITHIN)));
        }
    }

    /** Takes back alerts about something that was deleted. */
    void withdraw(String entryId) {
        List<String> ids = mongo.findAllAndRemove(Query.query(Criteria.where("entryId").is(entryId)), Notification.class)
                .stream().map(Notification::id).toList();
        mongo.remove(Query.query(Criteria.where("notificationId").in(ids)), Delivery.class);
    }

    Preferences preferences(String personId) {
        Preferences saved = mongo.findById(personId, Preferences.class);
        return saved == null ? Preferences.everything(personId) : saved;
    }

    private static String shorten(String text) {
        if (text == null || text.codePointCount(0, text.length()) <= LONGEST_BODY) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, LONGEST_BODY - 1)).stripTrailing() + "\u2026";
    }
}
