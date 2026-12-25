package com.dailyupdates.identity.application;

import java.time.Duration;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param codeTemplateId the SMS template for sign-in codes. It needs one variable, named "code"
 * @param serviceSecrets what each service sends to get a token for calling others, by service name
 */
@ConfigurationProperties("app.identity")
public record IdentityProperties(
        String peopleUrl,
        String encryptionKey,
        String hashKey,
        String codeTemplateId,
        @DefaultValue Map<String, String> serviceSecrets,
        @DefaultValue("5m") Duration codeLifetime,
        @DefaultValue("30s") Duration resendAfter,
        @DefaultValue("5") int codesPerHour,
        @DefaultValue("5") int codeAttempts,
        @DefaultValue("10m") Duration accessTokenLifetime,
        @DefaultValue("5m") Duration serviceTokenLifetime,
        @DefaultValue("60d") Duration refreshTokenLifetime,
        @DefaultValue("90d") Duration signingKeyLifetime) {

    private static final int SHORTEST_SECRET = 32;

    public IdentityProperties {
        if (codeTemplateId == null || codeTemplateId.isBlank()) {
            throw new IllegalArgumentException("Set MSG91_CODE_TEMPLATE_ID");
        }
        serviceSecrets.forEach((service, secret) -> {
            if (secret.length() < SHORTEST_SECRET) {
                throw new IllegalArgumentException("The secret of " + service + " must have at least " + SHORTEST_SECRET + " characters");
            }
        });
    }
}
