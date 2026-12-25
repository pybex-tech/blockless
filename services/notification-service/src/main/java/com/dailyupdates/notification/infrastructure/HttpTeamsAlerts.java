package com.dailyupdates.notification.infrastructure;

import com.dailyupdates.common.clients.ServiceTokens;
import com.dailyupdates.common.clients.Timeouts;
import com.dailyupdates.notification.application.TeamsAlerts;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

/** Called once per attempt, because an alert sent twice shows twice. Sender tries again later. */
@Component
class HttpTeamsAlerts implements TeamsAlerts {

    record Alert(String personId, String title, String body) {
    }

    private final RestClient http;

    HttpTeamsAlerts(RestClient.Builder builder, ServiceTokens tokens, @Value("${app.calendar-url}") String calendarUrl) {
        this.http = builder.baseUrl(calendarUrl).requestFactory(Timeouts.slow())
                .requestInitializer(request -> request.getHeaders().setBearerAuth(tokens.current())).build();
    }

    @Override
    public boolean send(String personId, String title, String body) {
        try {
            http.post().uri("/internal/teams-alerts").body(new Alert(personId, title, body)).retrieve().toBodilessEntity();
            return true;
        } catch (HttpClientErrorException.NotFound e) {
            return false;
        }
    }
}
