package com.dailyupdates.dashboard.infrastructure;

import java.util.List;

import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.mongo.CollectionSetup;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaAdmin.NewTopics;

import static com.dailyupdates.common.mongo.CollectionSetup.ascending;

@Configuration
class DashboardConfiguration {

    @Bean
    InitializingBean dashboardCollections(CollectionSetup setup) {
        return () -> setup
                .collection("taskCopies", List.of("organisationId", "projectId", "name", "assigneeId", "status", "version"),
                        ascending("organisationId", "status", "assigneeId", "projectId"))
                .collection("dayPosts",
                        List.of("organisationId", "personId", "workDate", "taskId", "projectId", "status", "writtenAt", "postedAt"),
                        ascending("organisationId", "workDate", "personId", "projectId"),
                        ascending("organisationId", "personId", "workDate"),
                        ascending("taskId", "writtenAt"));
    }

    @Bean
    NewTopics topics(@Value("${app.kafka.replicas}") int replicas) {
        return new NewTopics(
                Topics.deadLetters("dashboard-service", Topics.TASK, replicas),
                Topics.deadLetters("dashboard-service", Topics.THREAD, replicas));
    }
}
