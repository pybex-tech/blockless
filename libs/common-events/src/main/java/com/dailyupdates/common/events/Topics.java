package com.dailyupdates.common.events;

import java.time.Duration;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.kafka.config.TopicBuilder;

public final class Topics {

    public static final String PERSON = "people.person.v1";
    public static final String ORGANISATION = "people.organisation.v1";
    public static final String PROJECT = "work.project.v1";
    public static final String TASK = "work.task.v1";
    public static final String THREAD = "updates.thread.v1";
    public static final String SESSION = "identity.session.v1";
    public static final String DAY_OFF = "calendar.day-off.v1";

    private static final int PARTITIONS = 6;

    private Topics() {
    }

    /** Keeps the latest event per key for ever, so a new service can rebuild its copy from the start. */
    public static NewTopic latestPerKey(String name, int replicas) {
        return TopicBuilder.name(name).partitions(PARTITIONS).replicas(replicas).compact()
                .config(TopicConfig.MIN_COMPACTION_LAG_MS_CONFIG, millis(Duration.ofDays(7)))
                .build();
    }

    public static NewTopic keptFor(String name, Duration age, int replicas) {
        return TopicBuilder.name(name).partitions(PARTITIONS).replicas(replicas)
                .config(TopicConfig.RETENTION_MS_CONFIG, millis(age))
                .build();
    }

    /** Where a service parks events it could not process, for example {@code work.people.person.v1.dlt}. */
    public static String deadLetter(String service, String topic) {
        return service.replace("-service", "") + "." + topic + ".dlt";
    }

    /** One partition is enough, because these topics are nearly always empty. Kafka limits partitions per server. */
    public static NewTopic deadLetters(String service, String topic, int replicas) {
        return TopicBuilder.name(deadLetter(service, topic)).partitions(1).replicas(replicas)
                .config(TopicConfig.RETENTION_MS_CONFIG, millis(Duration.ofDays(30)))
                .build();
    }

    private static String millis(Duration duration) {
        return Long.toString(duration.toMillis());
    }
}
