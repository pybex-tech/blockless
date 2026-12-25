package com.dailyupdates.media.infrastructure;

import java.util.List;

import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.mongo.CollectionSetup;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import static com.dailyupdates.common.mongo.CollectionSetup.ascending;

@Configuration
class MediaConfiguration {

    @Bean
    InitializingBean mediaCollections(CollectionSetup setup) {
        return () -> setup.collection("files",
                List.of("organisationId", "projectId", "uploaderId", "name", "type", "sizeBytes", "status", "createdAt"),
                ascending("status"), ascending("claimId", "createdAt"));
    }

    @Bean
    NewTopic threadDeadLetters(@Value("${app.kafka.replicas}") int replicas) {
        return Topics.deadLetters("media-service", Topics.THREAD, replicas);
    }
}
