package com.dailyupdates.notification.infrastructure;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

import com.dailyupdates.common.clients.Timeouts;
import com.dailyupdates.notification.application.PushSender;
import org.springframework.http.HttpStatus;
import org.springframework.util.Assert;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

/** Sends through Firebase Cloud Messaging's HTTP v1 API, which also reaches iPhones. */
class FirebasePushSender implements PushSender {

    private final RestClient http;
    private final String projectId;
    private final Supplier<String> accessToken;

    FirebasePushSender(RestClient.Builder builder, String url, String projectId, Supplier<String> accessToken) {
        Assert.hasText(projectId, "Set FIREBASE_PROJECT_ID");
        this.http = builder.baseUrl(url).requestFactory(Timeouts.outside()).build();
        this.projectId = projectId;
        this.accessToken = accessToken;
    }

    @Override
    public void send(String token, String title, String body, Map<String, String> data) {
        Map<String, String> text = new HashMap<>(Map.of("title", title));
        if (body != null) {
            text.put("body", body);
        }
        try {
            http.post().uri("/v1/projects/{project}/messages:send", projectId)
                    .headers(headers -> headers.setBearerAuth(accessToken.get()))
                    .body(Map.of("message", Map.of("token", token, "notification", text, "data", data,
                            "android", Map.of("priority", "HIGH"))))
                    .retrieve().toBodilessEntity();
        } catch (HttpClientErrorException e) {
            String reason = e.getResponseBodyAsString();
            if (reason.contains("UNREGISTERED") || reason.contains("SENDER_ID_MISMATCH")) {
                throw new UnknownDeviceException();
            }
            if (e.getStatusCode() == HttpStatus.BAD_REQUEST) {
                throw new RefusedException("Firebase says the message is not valid");
            }
            throw e; // such as too many requests, or a problem with our own sign-in
        }
    }
}
