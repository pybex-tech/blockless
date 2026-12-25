package com.dailyupdates.common.clients;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import com.dailyupdates.common.web.ApiException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Talks to a small local server, so the real HTTP code runs. */
class OutsideCallsTest {

    private HttpServer server;
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    private volatile String reply = "{}";
    private String url;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", request -> {
            requests.add(request.getRequestMethod() + " " + request.getRequestURI() + " "
                    + request.getRequestHeaders().getFirst("Authorization") + " " + request.getRequestHeaders().getFirst("authkey") + " "
                    + new String(request.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            request.getResponseHeaders().set("Content-Type", "application/json");
            request.sendResponseHeaders(status, bytes.length);
            request.getResponseBody().write(bytes);
            request.close();
        });
        server.start();
        url = "http://localhost:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void sendsSmsThroughMsg91() {
        reply = "{\"type\":\"success\",\"message\":\"id\"}";
        new Msg91SmsSender(RestClient.builder(), url, "key-1").send("+915550104821", "template-1", Map.of("code", "482913"));
        assertThat(requests.getFirst()).contains("POST /api/v5/flow", "key-1", "\"template_id\":\"template-1\"",
                "\"mobiles\":\"915550104821\"", "\"code\":\"482913\"");
    }

    @Test
    void noticesWhenMsg91RefusesWithStatus200() {
        reply = "{\"type\":\"error\",\"message\":\"template not approved\"}";
        assertThatThrownBy(() -> new Msg91SmsSender(RestClient.builder(), url, "k").send("+915550104821", "t", Map.of()))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new Msg91SmsSender(RestClient.builder(), url, "")).hasMessageContaining("MSG91_AUTH_KEY");
    }

    @Test
    void keepsAServiceTokenUntilHalfItsLifeHasPassed() {
        reply = "{\"accessToken\":\"token-1\",\"expiresInSeconds\":300}";
        var clock = new MovableClock();
        var tokens = new IdentityServiceTokens(RestClient.builder(), url, "updates-service", "secret", clock);
        assertThat(tokens.current()).isEqualTo("token-1");
        clock.now = clock.now.plusSeconds(149);
        assertThat(tokens.current()).isEqualTo("token-1");
        assertThat(requests).hasSize(1);
        assertThat(requests.getFirst()).startsWith("POST /internal/service-tokens Basic ");
        reply = "{\"accessToken\":\"token-2\",\"expiresInSeconds\":300}";
        clock.now = clock.now.plusSeconds(2);
        assertThat(tokens.current()).isEqualTo("token-2");
    }

    @Test
    void tellsRefusalsFromFailures() {
        var service = new InternalService("test", url, RestClient.builder(), () -> "internal-token");
        status = 404;
        assertThat(get(service)).isEmpty();
        assertThat(requests.getFirst()).contains("Bearer internal-token");
        status = 409;
        assertThatThrownBy(() -> get(service)).isInstanceOf(HttpClientErrorException.Conflict.class);
        assertThat(requests).hasSize(2);
        status = 500;
        assertThatThrownBy(() -> get(service)).isInstanceOf(ApiException.class).extracting("code").isEqualTo("TRY_AGAIN_LATER");
        assertThat(requests).hasSize(4); // tried twice
    }

    private static java.util.Optional<String> get(InternalService service) {
        return service.call("down", http -> http.get().uri("/internal/x").retrieve().body(String.class));
    }

    private static class MovableClock extends Clock {
        Instant now = Instant.parse("2026-12-24T05:00:00Z");
        @Override public Instant instant() { return now; }
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
    }
}
