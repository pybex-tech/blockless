package com.dailyupdates.notification.domain;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** @param sessionId the sign-in it belongs to, so push stops when that ends */
@Document("devices")
public record Device(@Id String id, String organisationId, String personId, String sessionId, String token, Platform platform,
                     Instant registeredAt) {

    public enum Platform {
        ANDROID, IOS
    }

    public static String id(String personId, String deviceId) {
        return personId + ":" + deviceId;
    }
}
