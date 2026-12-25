package com.dailyupdates.updates.infrastructure;

import java.time.Duration;
import java.util.List;

import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.mongo.CollectionSetup;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.index.PartialIndexFilter;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.kafka.core.KafkaAdmin.NewTopics;

import static com.dailyupdates.common.mongo.CollectionSetup.ascending;

@Configuration
class UpdatesConfiguration {

    @Bean
    InitializingBean updatesCollections(CollectionSetup setup) {
        PartialIndexFilter updatesOnly = PartialIndexFilter.of(Criteria.where("kind").is("UPDATE"));
        return () -> setup
                .collection("threadEntries",
                        List.of("organisationId", "projectId", "taskId", "personId", "kind", "fileIds", "writtenAt", "postedAt"),
                        ascending("organisationId", "taskId", "_id"),
                        ascending("organisationId", "personId", "workDate", "_id").partial(updatesOnly),
                        ascending("organisationId", "workDate", "_id").partial(updatesOnly))
                .collection("taskCopies", List.of("organisationId", "projectId", "name", "assigneeId", "status", "version"));
    }

    @Bean
    NewTopics topics(@Value("${app.kafka.replicas}") int replicas) {
        return new NewTopics(
                Topics.keptFor(Topics.THREAD, Duration.ofDays(30), replicas),
                Topics.deadLetters("updates-service", Topics.TASK, replicas));
    }
}
