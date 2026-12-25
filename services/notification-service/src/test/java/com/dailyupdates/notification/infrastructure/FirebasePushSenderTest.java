package com.dailyupdates.notification.infrastructure;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import com.dailyupdates.notification.application.PushSender;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A small local server stands in for Google's sign-in and Firebase, so the real client code runs. */
class FirebasePushSenderTest {

    @TempDir Path folder;
    private HttpServer server;
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    private volatile String reply = "{}";
    private PushSender push;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", request -> {
            String body = new String(request.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            boolean signIn = request.getRequestURI().getPath().equals("/token");
            requests.add(request.getRequestMethod() + " " + request.getRequestURI() + " " + request.getRequestHeaders().getFirst("Authorization") + " " + body);
            byte[] bytes = (signIn ? "{\"access_token\":\"google-token\",\"expires_in\":3600,\"token_type\":\"Bearer\"}" : reply).getBytes(StandardCharsets.UTF_8);
            request.getResponseHeaders().set("Content-Type", "application/json");
            request.sendResponseHeaders(signIn ? 200 : status, bytes.length);
            request.getResponseBody().write(bytes);
            request.close();
        });
        server.start();
        String url = "http://localhost:" + server.getAddress().getPort();
        push = new PushConfiguration().firebase(RestClient.builder(), url, "daily-updates", serviceAccount(url).toString());
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void signsInToGoogleAndSends() {
        push.send("phone-1", "Meera gave you a task", null, Map.of("taskId", "t1"));
        push.send("phone-1", "Meera gave you a task", "Test scanners", Map.of("taskId", "t1"));
        assertThat(requests).hasSize(3); // one sign-in is enough for both
        assertThat(requests.get(0)).startsWith("POST /token");
        assertThat(requests.get(2)).startsWith("POST /v1/projects/daily-updates/messages:send Bearer google-token")
                .contains("\"token\":\"phone-1\"", "\"title\":\"Meera gave you a task\"", "\"body\":\"Test scanners\"", "\"taskId\":\"t1\"");
    }

    @Test
    void tellsDeadPhonesFromTemporaryTrouble() {
        status = 404;
        reply = "{\"error\":{\"status\":\"NOT_FOUND\",\"details\":[{\"errorCode\":\"UNREGISTERED\"}]}}";
        assertThatThrownBy(this::send).isInstanceOf(PushSender.UnknownDeviceException.class);
        reply = "{\"error\":{\"status\":\"NOT_FOUND\"}}"; // a wrong project, for example
        assertThatThrownBy(this::send).isInstanceOf(HttpClientErrorException.class);
        status = 400;
        assertThatThrownBy(this::send).isInstanceOf(PushSender.RefusedException.class);
        status = 429;
        assertThatThrownBy(this::send).isInstanceOf(HttpClientErrorException.class);
        status = 503;
        assertThatThrownBy(this::send).isInstanceOf(HttpServerErrorException.class);
    }

    private void send() {
        push.send("phone-1", "t", "b", Map.of());
    }

    private Path serviceAccount(String url) throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        String key = "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder().encodeToString(generator.generateKeyPair().getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
        return Files.writeString(folder.resolve("account.json"), JsonMapper.builder().build().writeValueAsString(Map.of(
                "type", "service_account", "project_id", "daily-updates", "private_key_id", "k1", "private_key", key,
                "client_email", "push@example.com", "client_id", "1", "token_uri", url + "/token")));
    }
}
