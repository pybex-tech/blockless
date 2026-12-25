package com.dailyupdates.notification.application;

import java.time.Clock;

import com.dailyupdates.common.mongo.MongoTransactions;
import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.notification.domain.Device;
import com.dailyupdates.notification.domain.Device.Platform;
import com.dailyupdates.notification.domain.Preferences;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

/** Where to send someone's push messages, and which ones they want. */
@Service
public class Devices {

    private final MongoTemplate mongo;
    private final MongoTransactions transactions;
    private final Alerts alerts;
    private final Clock clock;

    Devices(MongoTemplate mongo, MongoTransactions transactions, Alerts alerts, Clock clock) {
        this.mongo = mongo;
        this.transactions = transactions;
        this.alerts = alerts;
        this.clock = clock;
    }

    /** If someone else used this phone before, they stop getting messages on it. */
    public void register(CurrentPerson me, String deviceId, String token, Platform platform) {
        String id = Device.id(me.id(), deviceId);
        transactions.run(() -> {
            mongo.remove(Query.query(Criteria.where("token").is(token).and("_id").ne(id)), Device.class);
            mongo.save(new Device(id, me.organisationId(), me.id(), me.sessionId(), token, platform, clock.instant()));
        });
    }

    public void remove(CurrentPerson me, String deviceId) {
        mongo.remove(Query.query(Criteria.where("_id").is(Device.id(me.id(), deviceId))), Device.class);
    }

    public Preferences preferences(CurrentPerson me) {
        return alerts.preferences(me.id());
    }

    public void change(Preferences preferences) {
        mongo.save(preferences);
    }
}
