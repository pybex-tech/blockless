package com.dailyupdates.notification.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;

import com.dailyupdates.common.clients.SmsSender;
import com.dailyupdates.common.directory.OrganisationCopy;
import com.dailyupdates.common.directory.PersonCopy;
import com.dailyupdates.notification.domain.Delivery;
import com.dailyupdates.notification.domain.Device;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;

/** Sends what is waiting, and tries again later if that fails. Several copies of the service can run this at once. */
@Component
class Sender {

    private static final Logger log = LoggerFactory.getLogger(Sender.class);
    private static final int BATCH = 50;
    /** Longer than any attempt can take, so nobody else picks it up meanwhile. */
    private static final Duration HELD_FOR = Duration.ofMinutes(1);
    private static final Duration LONGEST_WAIT = Duration.ofMinutes(15);
    /** Indian operators refuse messages with a longer value filled in. */
    private static final int LONGEST_SMS_VALUE = 30;

    private final MongoTemplate mongo;
    private final PushSender push;
    private final SmsSender sms;
    private final Contacts contacts;
    private final TeamsAlerts teams;
    private final MeterRegistry metrics;
    private final Clock clock;
    private final String inviteTemplateId;
    private final Duration firstWait;

    Sender(MongoTemplate mongo, PushSender push, SmsSender sms, Contacts contacts, TeamsAlerts teams, MeterRegistry metrics, Clock clock,
           @Value("${app.sms.invite-template-id}") String inviteTemplateId, @Value("${app.retry-after:10s}") Duration firstWait) {
        Assert.hasText(inviteTemplateId, "Set MSG91_INVITE_TEMPLATE_ID");
        this.mongo = mongo;
        this.push = push;
        this.sms = sms;
        this.contacts = contacts;
        this.teams = teams;
        this.metrics = metrics;
        this.clock = clock;
        this.inviteTemplateId = inviteTemplateId;
        this.firstWait = firstWait;
    }

    @Scheduled(fixedDelayString = "${app.send-every:1s}")
    void sendWaiting() {
        List<Delivery> batch;
        do {
            batch = takeBatch();
            try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
                batch.forEach(delivery -> threads.submit(() -> deliver(delivery)));
            }
        } while (batch.size() == BATCH);
    }

    private List<Delivery> takeBatch() {
        List<Delivery> batch = new ArrayList<>();
        while (batch.size() < BATCH) {
            Instant now = clock.instant();
            Delivery next = mongo.findAndModify(
                    Query.query(Criteria.where("nextAttemptAt").lte(now)).with(Sort.by("nextAttemptAt")),
                    new Update().inc("attempts", 1).set("nextAttemptAt", now.plus(HELD_FOR)),
                    FindAndModifyOptions.options().returnNew(true), Delivery.class);
            if (next == null) {
                break;
            }
            batch.add(next);
        }
        return batch;
    }

    private void deliver(Delivery delivery) {
        if (clock.instant().isAfter(delivery.expiresAt())) {
            log.warn("Gave up on {} {} after {} attempts", delivery.kind(), delivery.id(), delivery.attempts() - 1);
            finish(delivery, "expired");
            return;
        }
        try {
            boolean sent = switch (delivery.kind()) {
                case PUSH -> sendPush(delivery);
                case INVITE -> sendInvite(delivery);
                case TEAMS -> teams.send(delivery.personId(), delivery.title(), delivery.body());
            };
            finish(delivery, sent ? "sent" : "not-needed");
        } catch (PushSender.RefusedException e) {
            log.error("Push {} was refused: {}", delivery.id(), e.getMessage());
            finish(delivery, "refused");
        } catch (RuntimeException e) {
            // Only the kind of error, because its message may hold a phone number
            log.warn("Could not send {} {}, attempt {}: {}", delivery.kind(), delivery.id(), delivery.attempts(), e.getClass().getSimpleName());
            mongo.updateFirst(Query.query(Criteria.where("_id").is(delivery.id())),
                    Update.update("nextAttemptAt", clock.instant().plus(waitAfter(delivery.attempts()))), Delivery.class);
        }
    }

    private boolean sendPush(Delivery delivery) {
        Device device = mongo.findById(delivery.device(), Device.class);
        if (device == null) { // signed out since
            return false;
        }
        try {
            push.send(device.token(), delivery.title(), delivery.body(), delivery.data());
            return true;
        } catch (PushSender.UnknownDeviceException e) {
            // Unless the app has registered a new token in the meantime
            mongo.remove(Query.query(Criteria.where("_id").is(device.id()).and("token").is(device.token())), Device.class);
            return false;
        }
    }

    private boolean sendInvite(Delivery delivery) {
        PersonCopy person = mongo.findById(delivery.personId(), PersonCopy.class);
        if (person == null || !"INVITED".equals(person.status())) { // they have already joined, or left
            return false;
        }
        OrganisationCopy organisation = mongo.findById(delivery.organisationId(), OrganisationCopy.class);
        if (organisation == null) {
            throw new IllegalStateException("Organisation is not known yet");
        }
        Optional<String> phone = contacts.phoneOf(person.id());
        phone.ifPresent(number -> sms.send(number, inviteTemplateId,
                Map.of("name", smsValue(person.name()), "organisation", smsValue(organisation.name()))));
        return phone.isPresent();
    }

    private void finish(Delivery delivery, String result) {
        mongo.remove(delivery);
        metrics.counter("deliveries", "kind", delivery.kind().name(), "result", result).increment();
    }

    private Duration waitAfter(int attempts) {
        Duration wait = firstWait.multipliedBy(1L << Math.min(attempts - 1, 10));
        return wait.compareTo(LONGEST_WAIT) > 0 ? LONGEST_WAIT : wait;
    }

    private static String smsValue(String text) {
        return text.codePointCount(0, text.length()) <= LONGEST_SMS_VALUE ? text
                : text.substring(0, text.offsetByCodePoints(0, LONGEST_SMS_VALUE)).strip();
    }
}
