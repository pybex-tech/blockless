package com.dailyupdates.identity.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import com.dailyupdates.common.events.Outbox;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.events.contract.SessionEnded;
import com.dailyupdates.common.mongo.Ids;
import com.dailyupdates.common.mongo.MongoTransactions;
import com.dailyupdates.common.security.Role;
import com.dailyupdates.identity.domain.RefreshToken;
import com.dailyupdates.identity.domain.Session;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Service
public class Sessions {

    public record Tokens(String accessToken, long accessTokenExpiresInSeconds, String refreshToken) {
    }

    private final MongoTemplate mongo;
    private final MongoTransactions transactions;
    private final StringRedisTemplate redis;
    private final TokenIssuer issuer;
    private final Outbox outbox;
    private final IdentityProperties properties;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    Sessions(MongoTemplate mongo, MongoTransactions transactions, StringRedisTemplate redis, TokenIssuer issuer,
             Outbox outbox, IdentityProperties properties, Clock clock) {
        this.mongo = mongo;
        this.transactions = transactions;
        this.redis = redis;
        this.issuer = issuer;
        this.outbox = outbox;
        this.properties = properties;
        this.clock = clock;
    }

    Tokens start(People.Person person, String deviceName) {
        Instant now = clock.instant();
        String refreshToken = newRefreshToken();
        Session session = new Session(Ids.next(), person.id(), person.organisationId(), person.role(), deviceName,
                now, now, now.plus(properties.refreshTokenLifetime()));
        transactions.run(() -> {
            mongo.insert(session);
            mongo.insert(new RefreshToken(hash(refreshToken), session.id(), null, session.expiresAt()));
        });
        return tokens(session, refreshToken);
    }

    /** Swaps a refresh token for a new pair. A token used twice may have been stolen, so that ends the session. */
    Optional<Tokens> refresh(String oldToken) {
        String newToken = newRefreshToken();
        record Outcome(Session session, String stolenSessionId) {
        }
        Outcome outcome = transactions.run(() -> {
            Instant now = clock.instant();
            RefreshToken saved = mongo.findById(hash(oldToken), RefreshToken.class);
            if (saved == null || saved.expiresAt().isBefore(now)) {
                return new Outcome(null, null);
            }
            if (saved.usedAt() != null) {
                Session stolen = mongo.findById(saved.sessionId(), Session.class);
                if (stolen != null) {
                    delete(stolen);
                }
                return new Outcome(null, saved.sessionId());
            }
            Session session = mongo.findById(saved.sessionId(), Session.class);
            if (session == null) {
                return new Outcome(null, null);
            }
            Session renewed = new Session(session.id(), session.personId(), session.organisationId(), session.role(),
                    session.deviceName(), session.createdAt(), now, now.plus(properties.refreshTokenLifetime()));
            mongo.save(renewed);
            mongo.save(new RefreshToken(saved.hash(), saved.sessionId(), now, saved.expiresAt()));
            mongo.insert(new RefreshToken(hash(newToken), session.id(), null, renewed.expiresAt()));
            return new Outcome(renewed, null);
        });
        if (outcome.stolenSessionId() != null) {
            blockAccessTokens(outcome.stolenSessionId());
        }
        return Optional.ofNullable(outcome.session()).map(session -> tokens(session, newToken));
    }

    public List<Session> of(String personId) {
        return mongo.find(Query.query(Criteria.where("personId").is(personId))
                .with(Sort.by(Sort.Direction.DESC, "lastUsedAt")), Session.class);
    }

    /** Returns false if this person has no such session. */
    public boolean end(String personId, String sessionId) {
        boolean ended = transactions.run(() -> {
            Session session = mongo.findById(sessionId, Session.class);
            if (session == null || !session.personId().equals(personId)) {
                return false;
            }
            delete(session);
            return true;
        });
        if (ended) {
            blockAccessTokens(sessionId);
        }
        return ended;
    }

    public void endAll(String personId) {
        of(personId).forEach(session -> end(personId, session.id()));
    }

    /** The new role is used from the next refresh, so within the life of one access token. */
    public void changeRole(String personId, Role role) {
        mongo.updateMulti(Query.query(Criteria.where("personId").is(personId).and("role").ne(role)),
                Update.update("role", role), Session.class);
    }

    private void delete(Session session) {
        mongo.remove(Query.query(Criteria.where("_id").is(session.id())), Session.class);
        mongo.remove(Query.query(Criteria.where("sessionId").is(session.id())), RefreshToken.class);
        outbox.publish(Topics.SESSION, session.personId(), "SESSION_ENDED", session.organisationId(), session.personId(),
                new SessionEnded(session.id(), session.personId()));
    }

    /** The gateway checks this list, because an access token stays valid until it expires. */
    private void blockAccessTokens(String sessionId) {
        redis.opsForValue().set("revoked:session:" + sessionId, "1", properties.accessTokenLifetime().plusMinutes(2));
    }

    private Tokens tokens(Session session, String refreshToken) {
        return new Tokens(issuer.accessToken(session), properties.accessTokenLifetime().toSeconds(), refreshToken);
    }

    private String newRefreshToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return "r1." + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
