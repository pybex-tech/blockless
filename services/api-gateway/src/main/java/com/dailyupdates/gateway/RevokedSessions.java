package com.dailyupdates.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/** Sessions that ended while their access token was still valid. identity-service writes this list. */
@Component
class RevokedSessions {

    private static final Logger log = LoggerFactory.getLogger(RevokedSessions.class);

    private final ReactiveStringRedisTemplate redis;

    RevokedSessions(ReactiveStringRedisTemplate redis) {
        this.redis = redis;
    }

    /** If Redis is down, requests are let through. Access tokens last 10 minutes, so that is the most this can cost. */
    Mono<Boolean> contains(String sessionId) {
        return redis.hasKey("revoked:session:" + sessionId)
                .onErrorResume(error -> {
                    log.error("Cannot check for ended sessions: {}", error.getMessage());
                    return Mono.just(false);
                });
    }
}
