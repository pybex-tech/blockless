package com.dailyupdates.calendar.infrastructure;

import java.time.Duration;
import java.util.List;

import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.mongo.CollectionSetup;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaAdmin.NewTopics;

import static com.dailyupdates.common.mongo.CollectionSetup.ascending;
import static com.dailyupdates.common.mongo.CollectionSetup.expireAfter;

@Configuration
class CalendarConfiguration {

    @Bean
    InitializingBean calendarCollections(CollectionSetup setup) {
        return () -> setup
                .collection("holidays", List.of("items", "version"))
                .collection("personDays", List.of("organisationId", "dates", "version"), ascending("organisationId"))
                .collection("connectAttempts", List.of("organisationId", "personId", "nonce", "codeVerifier", "expiresAt"),
                        expireAfter("expiresAt", Duration.ZERO))
                // One company's calendars must never end up in two organisations
                .collection("connections", List.of("connectionId", "tenantId", "connectedBy", "connectedAt", "nextSyncAt"),
                        ascending("tenantId").unique(), ascending("nextSyncAt"));
    }

    @Bean
    NewTopics topics(@Value("${app.kafka.replicas}") int replicas) {
        return new NewTopics(Topics.latestPerKey(Topics.DAY_OFF, replicas));
    }
}
