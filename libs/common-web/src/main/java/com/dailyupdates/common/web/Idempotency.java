package com.dailyupdates.common.web;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Optional;
import java.util.function.Supplier;

import com.dailyupdates.common.mongo.MongoTransactions;
import com.dailyupdates.common.security.CurrentPerson;
import org.springframework.data.mongodb.core.MongoTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Makes creating calls safe to repeat. The key and the new data are saved in one transaction, so a repeat of the
 * same request gets the first answer back instead of creating a second copy.
 */
public class Idempotency {

    private final MongoTemplate mongo;
    private final MongoTransactions transactions;
    private final JsonMapper json;
    private final Clock clock;

    public Idempotency(MongoTemplate mongo, MongoTransactions transactions, JsonMapper json, Clock clock) {
        this.mongo = mongo;
        this.transactions = transactions;
        this.json = json;
        this.clock = clock;
    }

    public <T> T once(CurrentPerson me, String action, String key, Object request, Class<T> type, Supplier<T> create) {
        return transactions.run(() -> earlier(me, action, key, request, type).orElseGet(() -> {
            T response = create.get();
            mongo.insert(new IdempotencyKey(id(me, action, key), hash(json.writeValueAsString(request)),
                    json.writeValueAsString(response), clock.instant()));
            return response;
        }));
    }

    /** The answer already given to this request, if any. Useful before calling another service, which can't be undone. */
    public <T> Optional<T> earlier(CurrentPerson me, String action, String key, Object request, Class<T> type) {
        IdempotencyKey earlier = mongo.findById(id(me, action, key), IdempotencyKey.class);
        if (earlier == null) {
            return Optional.empty();
        }
        if (!earlier.requestHash().equals(hash(json.writeValueAsString(request)))) {
            throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED", "This Idempotency-Key was used for a different request");
        }
        return Optional.of(json.readValue(earlier.response(), type));
    }

    /** Unique to this person and action. */
    public static String id(CurrentPerson me, String action, String key) {
        if (key == null || key.isBlank() || key.length() > 200) {
            throw ApiException.invalid("IDEMPOTENCY_KEY_REQUIRED", "Send a unique Idempotency-Key of up to 200 characters");
        }
        return me.id() + ":" + action + ":" + key;
    }

    private static String hash(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
