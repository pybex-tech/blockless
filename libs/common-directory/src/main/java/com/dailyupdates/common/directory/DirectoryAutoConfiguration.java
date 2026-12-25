package com.dailyupdates.common.directory;

import java.time.Clock;
import java.util.List;
import java.util.stream.Stream;

import com.dailyupdates.common.events.CommonEventsAutoConfiguration;
import com.dailyupdates.common.events.EventInbox;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.mongo.CollectionSetup;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.kafka.core.KafkaAdmin.NewTopics;

import static com.dailyupdates.common.mongo.CollectionSetup.ascending;

/** Gives a service its own copies of people, projects and organisations, so it can check permissions without asking others. */
@AutoConfiguration(after = CommonEventsAutoConfiguration.class)
public class DirectoryAutoConfiguration {

    @Bean
    Directory directory(MongoTemplate mongo, Clock clock) {
        return new Directory(mongo, clock);
    }

    @Bean
    DirectoryListeners directoryListeners(EventInbox inbox, MongoTemplate mongo, ObjectProvider<PersonEventHandler> personEvents) {
        return new DirectoryListeners(inbox, mongo, personEvents);
    }

    /** Leave and holidays, for the services that need to know who works today. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBooleanProperty("app.follow-days-off")
    static class DaysOffConfiguration {

        @Bean
        WorkCalendar workCalendar(MongoTemplate mongo) {
            return new WorkCalendar(mongo);
        }

        @Bean
        DaysOffListener daysOffListener(EventInbox inbox, MongoTemplate mongo) {
            return new DaysOffListener(inbox, mongo);
        }

        @Bean
        InitializingBean daysOffCollection(CollectionSetup setup) {
            return () -> setup.collection("daysOffCopies", List.of("dates", "version"));
        }

        @Bean
        NewTopics daysOffDeadLetters(@Value("${spring.application.name}") String service,
                                     @Value("${app.kafka.replicas}") int replicas) {
            return new NewTopics(Topics.deadLetters(service, Topics.DAY_OFF, replicas));
        }
    }

    @Bean
    InitializingBean directoryCollections(CollectionSetup setup) {
        return () -> setup
                .collection("personCopies", List.of("organisationId", "name", "role", "status", "version"),
                        ascending("organisationId", "managerId"))
                .collection("projectCopies", List.of("organisationId", "name", "managerId", "status", "memberIds", "version"))
                .collection("organisationCopies", List.of("name", "timeZone", "workingDays", "version"));
    }

    @Bean
    NewTopics directoryDeadLetters(@Value("${spring.application.name}") String service,
                                   @Value("${app.kafka.replicas}") int replicas) {
        return new NewTopics(Stream.of(Topics.PERSON, Topics.PROJECT, Topics.ORGANISATION)
                .map(topic -> Topics.deadLetters(service, topic, replicas))
                .toArray(NewTopic[]::new));
    }
}
