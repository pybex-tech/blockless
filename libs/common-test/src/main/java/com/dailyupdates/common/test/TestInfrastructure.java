package com.dailyupdates.common.test;

import java.util.UUID;

import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mongodb.MongoDBContainer;

/**
 * Starts real MongoDB, Kafka and Redis in Docker for tests. To use ones that are already running, set TEST_MONGO_URI
 * (a replica set, with no database name), TEST_KAFKA and TEST_REDIS_PORT.
 */
public class TestInfrastructure implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        String run = UUID.randomUUID().toString().substring(0, 8);
        TestPropertyValues.of(
                "spring.mongodb.uri=" + Mongo.URI.replaceFirst("(mongodb://[^/]+)/?", "$1/test_" + run),
                "spring.kafka.bootstrap-servers=" + Kafka.SERVERS,
                "app.kafka.group-suffix=-" + run,
                "spring.data.redis.host=" + Redis.HOST,
                "spring.data.redis.port=" + Redis.PORT,
                "app.kafka.replicas=1",
                "app.kafka.retry-for=2s").applyTo(context);
    }

    private static final class Mongo {
        static final String URI = external("TEST_MONGO_URI") != null ? external("TEST_MONGO_URI") : start();

        private static String start() {
            var mongo = new MongoDBContainer("mongo:8.0").withReplicaSet();
            mongo.start();
            return mongo.getConnectionString() + "/";
        }
    }

    private static final class Kafka {
        static final String SERVERS = external("TEST_KAFKA") != null ? external("TEST_KAFKA") : start();

        private static String start() {
            var kafka = new KafkaContainer("apache/kafka:4.3.2");
            kafka.start();
            return kafka.getBootstrapServers();
        }
    }

    /** Only some services use Redis, but starting it is cheap. */
    private static final class Redis {
        static final String HOST;
        static final String PORT;

        static {
            if (external("TEST_REDIS_PORT") != null) {
                HOST = "localhost";
                PORT = external("TEST_REDIS_PORT");
            } else {
                var redis = new GenericContainer<>("redis:8.6.3-alpine").withExposedPorts(6379);
                redis.start();
                HOST = redis.getHost();
                PORT = String.valueOf(redis.getMappedPort(6379));
            }
        }
    }

    private static String external(String name) {
        return System.getenv(name);
    }
}
