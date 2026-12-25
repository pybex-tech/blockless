package com.dailyupdates.common.clients;

import java.time.Clock;
import java.time.Instant;

import org.springframework.util.Assert;
import org.springframework.web.client.RestClient;

/** Swaps this service's secret for a token from identity-service, and keeps the token until shortly before it expires. */
class IdentityServiceTokens implements ServiceTokens {

    record Issued(String accessToken, long expiresInSeconds) {
    }

    private record Kept(String token, Instant renewAt) {
    }

    private final RestClient http;
    private final Clock clock;
    private volatile Kept kept;

    IdentityServiceTokens(RestClient.Builder builder, String identityUrl, String service, String secret, Clock clock) {
        Assert.hasText(secret, "Set app.service-tokens.secret, which lets " + service + " call other services");
        this.http = builder.baseUrl(identityUrl).requestFactory(Timeouts.internal())
                .defaultHeaders(headers -> headers.setBasicAuth(service, secret)).build();
        this.clock = clock;
    }

    @Override
    public String current() {
        Kept known = kept;
        if (known == null || !clock.instant().isBefore(known.renewAt())) {
            Issued issued = http.post().uri("/internal/service-tokens").retrieve().body(Issued.class);
            Assert.state(issued != null, "identity-service sent no token");
            known = new Kept(issued.accessToken(), clock.instant().plusSeconds(issued.expiresInSeconds() / 2));
            kept = known;
        }
        return known.token();
    }
}
