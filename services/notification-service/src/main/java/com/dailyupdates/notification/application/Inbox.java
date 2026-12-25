package com.dailyupdates.notification.application;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.dailyupdates.common.directory.Directory;
import com.dailyupdates.common.directory.PersonCopy;
import com.dailyupdates.common.directory.ProjectCopy;
import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.common.web.ApiException;
import com.dailyupdates.common.web.Cursor;
import com.dailyupdates.common.web.Page;
import com.dailyupdates.notification.domain.Notification;
import com.dailyupdates.notification.domain.TaskCopy;
import com.dailyupdates.notification.domain.Topic;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

@Service
public class Inbox {

    public record Named(String id, String name) {
    }

    /** @param actor show this name before the title. Null for the daily reminder */
    public record View(String id, Topic topic, Named actor, String title, String body, Named task, Named project,
                       Instant createdAt, boolean read) {
    }

    public record InboxPage(List<View> items, long unreadCount, String nextCursor) {
    }

    private final MongoTemplate mongo;
    private final Directory directory;
    private final Clock clock;

    Inbox(MongoTemplate mongo, Directory directory, Clock clock) {
        this.mongo = mongo;
        this.directory = directory;
        this.clock = clock;
    }

    /** Newest first. */
    public InboxPage list(CurrentPerson me, String cursor, int limit) {
        Criteria criteria = Criteria.where("personId").is(me.id());
        if (cursor != null) {
            criteria.and("_id").lt(Cursor.decode(cursor).id());
        }
        Page<View> page = Page.of(
                mongo.find(new Query(criteria).with(Sort.by(Sort.Direction.DESC, "_id")).limit(limit + 1), Notification.class),
                limit, notification -> Cursor.byId(notification.id()), this::views);
        return new InboxPage(page.items(), mongo.count(unread(me), Notification.class), page.nextCursor());
    }

    public void markRead(CurrentPerson me, String notificationId) {
        Notification notification = mongo.findById(notificationId, Notification.class);
        if (notification == null || !notification.personId().equals(me.id())) {
            throw ApiException.notFound("Notification");
        }
        mongo.updateFirst(unread(me).addCriteria(Criteria.where("_id").is(notificationId)),
                Update.update("readAt", clock.instant()), Notification.class);
    }

    public void markAllRead(CurrentPerson me) {
        mongo.updateMulti(unread(me), Update.update("readAt", clock.instant()), Notification.class);
    }

    private static Query unread(CurrentPerson me) {
        return Query.query(Criteria.where("personId").is(me.id()).and("readAt").isNull());
    }

    private List<View> views(List<Notification> notifications) {
        Map<String, PersonCopy> people = directory.people(ids(notifications, Notification::actorId));
        Map<String, ProjectCopy> projects = directory.projects(ids(notifications, Notification::projectId));
        Map<String, TaskCopy> tasks = mongo.find(Query.query(Criteria.where("_id").in(ids(notifications, Notification::taskId))), TaskCopy.class)
                .stream().collect(Collectors.toMap(TaskCopy::id, Function.identity()));
        return notifications.stream().map(notification -> new View(notification.id(), notification.topic(),
                named(notification.actorId(), people, PersonCopy::name), notification.title(), notification.body(),
                named(notification.taskId(), tasks, TaskCopy::name), named(notification.projectId(), projects, ProjectCopy::name),
                notification.createdAt(), notification.readAt() != null)).toList();
    }

    private static List<String> ids(List<Notification> notifications, Function<Notification, String> id) {
        return notifications.stream().map(id).filter(Objects::nonNull).distinct().toList();
    }

    private static <T> Named named(String id, Map<String, T> known, Function<T, String> name) {
        return id == null ? null : new Named(id, known.containsKey(id) ? name.apply(known.get(id)) : null);
    }
}
