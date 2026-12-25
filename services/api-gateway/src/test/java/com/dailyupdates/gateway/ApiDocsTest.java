package com.dailyupdates.gateway;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import static org.assertj.core.api.Assertions.assertThat;

/** With the setting on. GatewayTest checks that nothing of this can be reached when it is off. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "app.show-api-docs=true")
class ApiDocsTest {

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry settings) {
        GatewayTest.settings(settings);
    }

    @LocalServerPort int port;

    @Test
    void showsEveryServiceButStillNothingInternal() {
        var http = WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
        http.get().uri("/swagger-ui.html").exchange().expectStatus().is3xxRedirection().expectHeader().location("/swagger-ui/index.html");
        for (String file : List.of("index.html", "swagger-initializer.js", "swagger-ui-bundle.js", "swagger-ui.css")) {
            http.get().uri("/swagger-ui/" + file).exchange().expectStatus().isOk();
        }
        http.get().uri("/v3/api-docs/swagger-config").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.urls.length()").isEqualTo(9);
        http.get().uri("/docs/people").exchange().expectStatus().isOk()
                .expectBody(String.class).value(seen -> assertThat(seen).contains("GET /v3/api-docs"));
        http.get().uri("/internal/people/x/contact").exchange().expectStatus().isUnauthorized();
        http.get().uri("/v1/people/me").exchange().expectStatus().isUnauthorized();
    }
}
