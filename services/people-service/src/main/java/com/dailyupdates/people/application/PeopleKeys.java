package com.dailyupdates.people.application;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.people")
public record PeopleKeys(String encryptionKey, String hashKey) {
}
