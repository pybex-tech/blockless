package com.dailyupdates.identity.infrastructure;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import com.dailyupdates.common.web.ApiException;
import com.dailyupdates.identity.application.IdentityProperties;
import com.dailyupdates.identity.application.TokenIssuer;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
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
    void looksPeopleUpWithAnInternalToken() {
        reply = "{\"id\":\"p1\",\"organisationId\":\"o1\",\"name\":\"Rohan\",\"role\":\"EMPLOYEE\"}";
        assertThat(people().findByPhone("+915550104821")).get().extracting("name").isEqualTo("Rohan");
        assertThat(requests.getFirst()).contains("POST /internal/people/lookup Bearer internal-token", "+915550104821");
        assertThat(people().activate("p1")).isPresent();
        assertThat(requests.getLast()).startsWith("POST /internal/people/p1/activate");
    }

    @Test
    void anUnknownPersonIsNotAFailure() {
        status = 404;
        HttpPeople people = people();
        for (int i = 0; i < 150; i++) { // more than enough to open the circuit if these counted as failures
            assertThat(people.findByPhone("+915550000000")).isEmpty();
        }
        assertThat(requests).hasSize(150);
    }

    @Test
    void retriesOnceThenAsksThePersonToTryLater() {
        status = 500;
        assertThatThrownBy(() -> people().findByPhone("+915550104821")).isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo("TRY_AGAIN_LATER");
        assertThat(requests).hasSize(2);
    }

    private HttpPeople people() {
        TokenIssuer tokens = Mockito.mock(TokenIssuer.class);
        Mockito.when(tokens.serviceToken("identity-service")).thenReturn("internal-token");
        Duration any = Duration.ofMinutes(1);
        return new HttpPeople(RestClient.builder(), new IdentityProperties(url, "", "", "template", Map.of(), any, any, 5, 5, any, any, any, any), tokens);
    }
}
