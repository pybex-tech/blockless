package com.dailyupdates.identity.infrastructure;

import java.util.Map;
import java.util.Optional;

import com.dailyupdates.common.clients.InternalService;
import com.dailyupdates.common.security.InternalCallers;
import com.dailyupdates.identity.application.IdentityProperties;
import com.dailyupdates.identity.application.People;
import com.dailyupdates.identity.application.TokenIssuer;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
class HttpPeople implements People {

    private static final String IF_DOWN = "Sign-in is not available. Try again in a minute";

    private final InternalService people;

    HttpPeople(RestClient.Builder builder, IdentityProperties properties, TokenIssuer tokens) {
        this.people = new InternalService("people-service", properties.peopleUrl(), builder,
                () -> tokens.serviceToken(InternalCallers.IDENTITY));
    }

    @Override
    public Optional<Person> findByPhone(String phone) {
        return people.call(IF_DOWN, http -> http.post().uri("/internal/people/lookup").body(Map.of("phone", phone))
                .retrieve().body(Person.class));
    }

    @Override
    public Optional<Person> activate(String personId) {
        return people.call(IF_DOWN, http -> http.post().uri("/internal/people/{id}/activate", personId)
                .retrieve().body(Person.class));
    }
}
