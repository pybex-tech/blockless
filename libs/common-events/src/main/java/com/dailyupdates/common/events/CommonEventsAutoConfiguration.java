package com.dailyupdates.common.events;

import java.time.Clock;
import java.time.Duration;
import java.util.List;

import com.dailyupdates.common.mongo.CollectionSetup;
import com.dailyupdates.common.mongo.CommonMongoAutoConfiguration;
import com.dailyupdates.common.mongo.MongoTransactions;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.data.mongodb.autoconfigure.DataMongoAutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@AutoConfiguration(
        after = {CommonMongoAutoConfiguration.class, DataMongoAutoConfiguration.class, JacksonAutoConfiguration.class},
        before = KafkaAutoConfiguration.class)
public class CommonEventsAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    Outbox outbox(MongoTemplate mongo, JsonMapper json, Clock clock) {
        return new Outbox(mongo, json, clock);
    }

    @Bean
    EventInbox eventInbox(MongoTemplate mongo, MongoTransactions transactions, JsonMapper json, Clock clock,
                          MeterRegistry metrics) {
        return new EventInbox(mongo, transactions, json, clock, metrics);
    }

    @Bean
    InitializingBean eventCollections(CollectionSetup setup) {
        return () -> setup
                .collection("outbox", List.of("aggregatetype", "aggregateid", "type", "payload", "createdAt"),
                        CollectionSetup.expireAfter("createdAt", Duration.ofDays(7)))
                .collection("processedEvents", List.of("processedAt"),
                        CollectionSetup.expireAfter("processedAt", Duration.ofDays(45)));
    }

    /** Retries for about a minute, keeping events in order, then parks the event and moves on. */
    @Bean
    CommonErrorHandler kafkaErrorHandler(KafkaTemplate<?, ?> kafka, MeterRegistry metrics,
                                         @Value("${spring.application.name}") String service,
                                         @Value("${app.kafka.retry-for:60s}") Duration retryFor) {
        // Counted from 0, so that the alert also sees the first one
        var parked = Counter.builder("events.parked").description("Events moved to a dead-letter topic").register(metrics);
        var recoverer = new DeadLetterPublishingRecoverer(kafka,
                (message, error) -> new TopicPartition(Topics.deadLetter(service, message.topic()), -1));
        recoverer.setFailIfSendResultIsError(true);
        var backOff = new ExponentialBackOff(500, 2);
        backOff.setMaxInterval(15_000);
        backOff.setMaxElapsedTime(retryFor.toMillis());
        var handler = new DefaultErrorHandler((message, error) -> {
            recoverer.accept(message, error);
            parked.increment();
        }, backOff);
        handler.addNotRetryableExceptions(JacksonException.class, EventInbox.InvalidEventException.class);
        return handler;
    }
}
