package com.dailyupdates.identity.application;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/** Sign-in codes in Redis. Scripts keep each check and its counter in one step, so parallel guesses are all counted. */
@Component
class CodeStore {

    private static final RedisScript<Long> ALLOW = new DefaultRedisScript<>("""
            if redis.call('EXISTS', KEYS[1]) == 1 then return 0 end
            local sent = redis.call('INCR', KEYS[2])
            if sent == 1 then redis.call('EXPIRE', KEYS[2], 3600) end
            if sent > tonumber(ARGV[2]) then return 0 end
            redis.call('SET', KEYS[1], '1', 'EX', ARGV[1])
            return 1
            """, Long.class);

    private static final RedisScript<String> USE = new DefaultRedisScript<>("""
            local saved = redis.call('GET', KEYS[1])
            if not saved then return false end
            local tries = redis.call('INCR', KEYS[2])
            if tries == 1 then redis.call('EXPIRE', KEYS[2], ARGV[3]) end
            if tries > tonumber(ARGV[2]) then redis.call('DEL', KEYS[1]) return false end
            local split = string.find(saved, '|', 1, true)
            if string.sub(saved, 1, split - 1) ~= ARGV[1] then return false end
            redis.call('DEL', KEYS[1], KEYS[2])
            return string.sub(saved, split + 1)
            """, String.class);

    private final StringRedisTemplate redis;
    private final IdentityProperties properties;

    CodeStore(StringRedisTemplate redis, IdentityProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    boolean mayRequest(String phoneHash) {
        Long allowed = redis.execute(ALLOW, List.of("code:wait:{" + phoneHash + "}", "code:sent:{" + phoneHash + "}"),
                seconds(properties.resendAfter()), String.valueOf(properties.codesPerHour()));
        return Long.valueOf(1).equals(allowed);
    }

    /** An unknown phone number is stored with no person, so both cases look the same from outside. */
    void save(String challengeId, String codeHash, String personId) {
        redis.opsForValue().set(codeKey(challengeId), codeHash + "|" + personId, properties.codeLifetime());
    }

    /** Returns who the code was for, once. */
    Optional<String> use(String challengeId, String codeHash) {
        String personId = redis.execute(USE, List.of(codeKey(challengeId), "code:tries:{" + challengeId + "}"),
                codeHash, String.valueOf(properties.codeAttempts()), seconds(properties.codeLifetime()));
        return Optional.ofNullable(personId).filter(id -> !id.isEmpty());
    }

    private static String codeKey(String challengeId) {
        return "code:{" + challengeId + "}";
    }

    private static String seconds(Duration duration) {
        return String.valueOf(duration.toSeconds());
    }
}
