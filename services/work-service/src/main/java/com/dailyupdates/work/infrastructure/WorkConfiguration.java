package com.dailyupdates.work.infrastructure;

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
class WorkConfiguration {

    @Bean
    InitializingBean workCollections(CollectionSetup setup) {
        return () -> setup
                .collection("projects", List.of("organisationId", "name", "nameLower", "managerId", "status", "members"),
                        ascending("organisationId", "nameLower"),
                        ascending("organisationId", "members.personId"),
                        ascending("organisationId", "managerId"))
                .collection("tasks",
                        List.of("organisationId", "projectId", "name", "creatorId", "assigneeId", "dueDate", "status"),
                        ascending("organisationId", "assigneeId", "status", "dueDate"),
                        ascending("organisationId", "projectId", "status"))
                .collection("personCopies", List.of("organisationId", "name", "role", "status", "version"),
                        ascending("organisationId", "managerId"))
                .collection("organisationCopies", List.of("timeZone", "version"))
                .collection("projectDays", List.of("projectId", "date", "updates", "createdAt"),
                        expireAfter("createdAt", Duration.ofDays(60)));
    }

    @Bean
    NewTopics topics(@Value("${app.kafka.replicas}") int replicas) {
        return new NewTopics(Stream.concat(
                Stream.of(Topics.latestPerKey(Topics.PROJECT, replicas), Topics.latestPerKey(Topics.TASK, replicas)),
                Stream.of(Topics.PERSON, Topics.ORGANISATION, Topics.THREAD)
                        .map(topic -> Topics.deadLetters("work-service", topic, replicas)))
                .toArray(NewTopic[]::new));
    }
}
