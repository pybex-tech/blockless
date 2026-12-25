package com.dailyupdates.gateway;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.containers.GenericContainer;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"app.limits.sign-in-per-second=1", "app.limits.sign-in-burst=5"})
class GatewayTest {

    static final ECKey KEY = newKey();
    static final HttpServer SERVICES = startServices();

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry settings) {
        String url = "http://localhost:" + SERVICES.getAddress().getPort();
        List.of("IDENTITY_URL", "PEOPLE_URL", "UPDATES_URL", "MEDIA_URL", "NOTIFICATION_URL", "DASHBOARD_URL", "LOCATION_URL", "CALENDAR_URL").forEach(name -> settings.add(name, () -> url));
        settings.add("WORK_URL", () -> "http://localhost:1"); // nothing listens here
        String port = System.getenv("TEST_REDIS_PORT");
        if (port != null) {
            settings.add("REDIS_HOST", () -> "localhost");
            settings.add("REDIS_PORT", () -> port);
        } else {
            var redis = new GenericContainer<>("redis:8.6.3-alpine").withExposedPorts(6379);
            redis.start();
            settings.add("REDIS_HOST", redis::getHost);
            settings.add("REDIS_PORT", () -> redis.getMappedPort(6379));
        }
    }

    @LocalServerPort int port;
    @Autowired ReactiveStringRedisTemplate redis;
    WebTestClient http;

    @BeforeEach
    void setUp() {
        http = WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }

    @Test
    void passesOnSignedInRequestsWithoutFakeIdentityHeaders() {
        http.get().uri("/v1/people/me").header("Authorization", token("daily-updates", "s1", 600)).header("X-Person-Id", "someone-else")
                .exchange().expectStatus().isOk().expectBody(String.class)
                .value(seen -> assertThat(seen.toLowerCase()).contains("get /v1/people/me", "authorization").doesNotContain("x-person-id"));
    }

    @Test
    void sendsEachPathToAService() {
        for (String path : List.of("/v1/auth/sessions", "/v1/organisation", "/v1/updates?personId=me", "/v1/threads/t1/comments",
                "/v1/files/f1/link", "/v1/notifications", "/v1/notifications/preferences", "/v1/dashboard/team-today", "/v1/location/me",
                "/v1/holidays?year=2027", "/v1/integrations/microsoft", "/v1/integrations/microsoft/finish")) {
            http.get().uri(path).header("Authorization", token("daily-updates", "s1", 600))
                    .exchange().expectStatus().isOk().expectBody(String.class).value(seen -> assertThat(seen).contains(path));
        }
    }

    @Test
    void microsoftsPageComesBackWithoutAToken() {
        http.get().uri("/v1/integrations/microsoft/callback?state=s").exchange().expectStatus().isOk()
                .expectBody(String.class).value(seen -> assertThat(seen).contains("/v1/integrations/microsoft/callback?state=s"));
        for (String path : List.of("/v1/integrations/microsoft", "/v1/integrations/microsoft/callback/x", "/v1/holidays")) {
            http.get().uri(path).exchange().expectStatus().isUnauthorized();
        }
        http.post().uri("/v1/integrations/microsoft/finish").exchange().expectStatus().isUnauthorized();
    }

    @Test
    void saysSoWhenAServiceIsDown() {
        http.get().uri("/v1/tasks?assigneeId=me").header("Authorization", token("daily-updates", "s1", 600))
                .exchange().expectStatus().isEqualTo(503).expectBody().jsonPath("$.code").isEqualTo("TRY_AGAIN_LATER");
    }

    @Test
    void refusesMissingExpiredInternalAndForgedTokens() {
        for (String token : new String[] {null, "Bearer junk", token("daily-updates", "s", -600), token("daily-updates-internal", "s", 600)}) {
            http.get().uri("/v1/people/me").headers(headers -> {
                if (token != null) {
                    headers.set("Authorization", token);
                }
            }).exchange().expectStatus().isUnauthorized().expectBody().jsonPath("$.code").isEqualTo("SIGN_IN_REQUIRED");
        }
    }

    @Test
    void refusesEndedSessions() {
        String session = UUID.randomUUID().toString();
        String token = token("daily-updates", session, 600);
        http.get().uri("/v1/people/me").header("Authorization", token).exchange().expectStatus().isOk();
        redis.opsForValue().set("revoked:session:" + session, "1").block();
        http.get().uri("/v1/people/me").header("Authorization", token).exchange().expectStatus().isUnauthorized();
    }

    @Test
    void neverExposesInternalPaths() {
        for (String path : List.of("/internal/people/x/contact", "/internal/files/claim", "/internal/service-tokens", "/internal/.well-known/jwks.json", "/v1/people/..%2f..%2finternal/people/x/contact",
                "/v1/people/../../internal/people/x/contact", "/v3/api-docs", "/v3/api-docs/swagger-config", "/swagger-ui.html", "/swagger-ui/index.html", "/webjars/swagger-ui/index.html",
                "/docs/people", "/actuator/env")) {
            http.get().uri(java.net.URI.create("http://localhost:" + port + path)).header("Authorization", token("daily-updates", "s", 600))
                    .exchange().expectStatus().value(status -> assertThat(status).as(path).isIn(400, 401, 404));
        }
    }

    @Test
    void limitsSignInAttemptsPerAddress() {
        List<Integer> statuses = IntStream.range(0, 12).mapToObj(i -> http.post().uri("/v1/auth/token")
                .header("X-Forwarded-For", "10.0.0." + i) // must not help
                .exchange().returnResult(String.class).getStatus().value()).toList();
        assertThat(statuses).startsWith(200).contains(429);
        IntStream.range(0, 8).forEach(i -> http.post().uri("/v1/auth/token").exchange().returnResult(String.class).getStatus());
        http.post().uri("/v1/auth/token").exchange().expectStatus().isEqualTo(429)
                .expectBody().jsonPath("$.code").isEqualTo("TOO_MANY_REQUESTS");
    }

    private static String token(String audience, String session, int validFor) {
        try {
            var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(KEY.getKeyID()).build(),
                    new JWTClaimsSet.Builder().issuer("https://identity.daily-updates").audience(audience).subject("rohan")
                            .claim("sid", session).expirationTime(Date.from(Instant.now().plusSeconds(validFor))).build());
            jwt.sign(new ECDSASigner(KEY));
            return "Bearer " + jwt.serialize();
        } catch (com.nimbusds.jose.JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ECKey newKey() {
        try {
            return new ECKeyGenerator(Curve.P_256).keyID("test").generate();
        } catch (com.nimbusds.jose.JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Stands in for all the services: serves the signing keys and echoes every other request. */
    private static HttpServer startServices() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/", request -> {
                String body = request.getRequestURI().getPath().endsWith("jwks.json") ? new JWKSet(KEY.toPublicJWK()).toString()
                        : request.getRequestMethod() + " " + request.getRequestURI() + " " + request.getRequestHeaders().keySet();
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                request.sendResponseHeaders(200, bytes.length);
                request.getResponseBody().write(bytes);
                request.close();
            });
            server.start();
            return server;
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
