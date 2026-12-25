package com.dailyupdates.identity.application;

import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import com.dailyupdates.common.mongo.Ids;
import com.dailyupdates.common.security.TextCipher;
import com.dailyupdates.identity.domain.SigningKey;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;

/** The keys that sign tokens. A new one is made when the newest gets old; the old one stays valid for a day. */
@Component
public class SigningKeys {

    private static final Duration OVERLAP = Duration.ofDays(1);
    private static final Duration CACHE = Duration.ofMinutes(1);

    private final MongoTemplate mongo;
    private final TextCipher cipher;
    private final IdentityProperties properties;
    private final Clock clock;
    private volatile Cached cached;

    private record Cached(List<ECKey> newestFirst, Instant newestCreatedAt, Instant readAt) {
    }

    SigningKeys(MongoTemplate mongo, TextCipher cipher, IdentityProperties properties, Clock clock) {
        this.mongo = mongo;
        this.cipher = cipher;
        this.properties = properties;
        this.clock = clock;
    }

    ECKey current() {
        Cached keys = keys();
        if (keys.newestFirst().isEmpty() || keys.newestCreatedAt().plus(properties.signingKeyLifetime()).isBefore(clock.instant())) {
            create();
            keys = read();
        }
        return keys.newestFirst().getFirst();
    }

    public JWKSet publicKeys() {
        List<JWK> keys = keys().newestFirst().stream().<JWK>map(ECKey::toPublicJWK).toList();
        return new JWKSet(keys);
    }

    private Cached keys() {
        Cached keys = cached;
        return keys == null || keys.readAt().plus(CACHE).isBefore(clock.instant()) ? read() : keys;
    }

    private Cached read() {
        Instant now = clock.instant();
        List<SigningKey> saved = mongo.find(Query.query(Criteria.where("expiresAt").gt(now))
                .with(Sort.by(Sort.Direction.DESC, "createdAt", "_id")), SigningKey.class);
        Cached keys = new Cached(saved.stream().map(this::parse).toList(),
                saved.isEmpty() ? null : saved.getFirst().createdAt(), now);
        cached = keys;
        return keys;
    }

    private void create() {
        try {
            Instant now = clock.instant();
            ECKey key = new ECKeyGenerator(Curve.P_256).keyID(Ids.next()).generate();
            mongo.insert(new SigningKey(key.getKeyID(), cipher.encrypt(key.toJSONString()), now,
                    now.plus(properties.signingKeyLifetime()).plus(OVERLAP)));
        } catch (JOSEException e) {
            throw new IllegalStateException("Could not create a signing key", e);
        }
    }

    private ECKey parse(SigningKey key) {
        try {
            return ECKey.parse(cipher.decrypt(key.encryptedKey()));
        } catch (ParseException e) {
            throw new IllegalStateException("Signing key " + key.id() + " is damaged", e);
        }
    }
}
