package com.dailyupdates.notification.infrastructure;

import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;

import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.mongo.CollectionSetup;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaAdmin.NewTopics;

import static com.dailyupdates.common.mongo.CollectionSetup.ascending;
import static com.dailyupdates.common.mongo.CollectionSetup.expireAfter;

@Configuration
class NotificationConfiguration {

    @Bean
    InitializingBean notificationCollections(CollectionSetup setup) {
        return () -> setup
                .collection("notifications", List.of("organisationId", "personId", "topic", "title", "createdAt"),
                        ascending("personId", "_id"), ascending("personId", "readAt"), ascending("entryId").sparse(),
                        expireAfter("createdAt", Duration.ofDays(90)))
                .collection("deliveries", List.of("kind", "organisationId", "personId", "attempts", "nextAttemptAt", "expiresAt"),
                        ascending("nextAttemptAt"), ascending("personId"), ascending("notificationId").sparse())
                // The app registers again each time it opens, so this only removes phones no longer in use
                .collection("devices", List.of("organisationId", "personId", "token", "platform", "registeredAt"),
                        ascending("personId"), ascending("token").unique(), expireAfter("registeredAt", Duration.ofDays(60)))
                .collection("preferences", List.of("tasks", "updates", "comments", "reminders"))
                .collection("reminderLogs", List.of("sentAt"), expireAfter("sentAt", Duration.ofDays(2)))
                .collection("taskCopies", List.of("organisationId", "projectId", "name", "creatorId", "assigneeId", "status", "version"),
                        ascending("organisationId", "status", "assigneeId"));
    }

    @Bean
    NewTopics deadLetters(@Value("${app.kafka.replicas}") int replicas) {
        return new NewTopics(Stream.of(Topics.TASK, Topics.THREAD, Topics.SESSION)
                .map(topic -> Topics.deadLetters("notification-service", topic, replicas))
                .toArray(NewTopic[]::new));
    }
}
