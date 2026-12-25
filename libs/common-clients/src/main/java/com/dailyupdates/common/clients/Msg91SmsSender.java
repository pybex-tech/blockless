package com.dailyupdates.common.clients;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.util.Assert;
import org.springframework.web.client.RestClient;

/** Sends messages through MSG91's Flow API. */
public class Msg91SmsSender implements SmsSender {

    private final RestClient http;

    public Msg91SmsSender(RestClient.Builder builder, String url, String authKey) {
        Assert.hasText(authKey, "Set MSG91_AUTH_KEY");
        this.http = builder.baseUrl(url).defaultHeader("authkey", authKey).requestFactory(Timeouts.outside()).build();
    }

    @Override
    public void send(String phone, String templateId, Map<String, String> variables) {
        Map<String, String> recipient = new HashMap<>(variables);
        recipient.put("mobiles", phone.substring(1)); // MSG91 wants the number without its "+"
        Map<?, ?> reply = http.post().uri("/api/v5/flow")
                .body(Map.of("template_id", templateId, "recipients", List.of(recipient)))
                .retrieve().body(Map.class);
        if (reply == null || !"success".equals(reply.get("type"))) { // MSG91 can report errors with status 200
            throw new IllegalStateException("MSG91 refused the message");
        }
    }
}
