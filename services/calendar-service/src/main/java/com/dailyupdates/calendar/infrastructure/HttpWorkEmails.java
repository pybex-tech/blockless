package com.dailyupdates.calendar.infrastructure;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import com.dailyupdates.calendar.application.WorkEmails;
import com.dailyupdates.common.clients.InternalService;
import com.dailyupdates.common.clients.ServiceTokens;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
class HttpWorkEmails implements WorkEmails {

    record WorkEmail(String personId, String workEmail) {
    }

    private final InternalService people;

    HttpWorkEmails(RestClient.Builder builder, ServiceTokens tokens, @Value("${app.people-url}") String peopleUrl) {
        this.people = new InternalService("people-service", peopleUrl, builder, tokens);
    }

    @Override
    public Map<String, String> of(String organisationId) {
        return people.call("Work e-mail addresses are not available", http -> http.get()
                        .uri("/internal/people/work-emails?organisationId={id}", organisationId)
                        .retrieve().body(new ParameterizedTypeReference<List<WorkEmail>>() { })).orElseThrow().stream()
                .collect(Collectors.toMap(WorkEmail::personId, WorkEmail::workEmail));
    }
}
