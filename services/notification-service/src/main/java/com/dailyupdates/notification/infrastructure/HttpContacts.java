package com.dailyupdates.notification.infrastructure;

import java.util.Optional;

import com.dailyupdates.common.clients.InternalService;
import com.dailyupdates.common.clients.ServiceTokens;
import com.dailyupdates.notification.application.Contacts;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
class HttpContacts implements Contacts {

    record Contact(String phone) {
    }

    private final InternalService people;

    HttpContacts(RestClient.Builder builder, ServiceTokens tokens, @Value("${app.people-url}") String peopleUrl) {
        this.people = new InternalService("people-service", peopleUrl, builder, tokens);
    }

    @Override
    public Optional<String> phoneOf(String personId) {
        return people.call("Phone numbers are not available", http -> http.get().uri("/internal/people/{id}/contact", personId)
                .retrieve().body(Contact.class)).map(Contact::phone);
    }
}
