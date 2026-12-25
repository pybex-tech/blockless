package com.dailyupdates.identity.api;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

import com.dailyupdates.common.web.ApiException;
import com.dailyupdates.identity.application.IdentityProperties;
import com.dailyupdates.identity.application.TokenIssuer;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Gives the other services short-lived tokens for calling each other. Uses HTTP Basic: service name and secret. */
@Hidden
@RestController
class ServiceTokenController {

    record Issued(String accessToken, long expiresInSeconds) {
    }

    private final TokenIssuer tokens;
    private final IdentityProperties properties;

    ServiceTokenController(TokenIssuer tokens, IdentityProperties properties) {
        this.tokens = tokens;
        this.properties = properties;
    }

    @PostMapping("/internal/service-tokens")
    Issued issue(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        for (var service : properties.serviceSecrets().entrySet()) {
            String expected = "Basic " + Base64.getEncoder().encodeToString(
                    (service.getKey() + ":" + service.getValue()).getBytes(StandardCharsets.UTF_8));
            if (authorization != null && MessageDigest.isEqual( // takes the same time however much of it matches
                    expected.getBytes(StandardCharsets.UTF_8), authorization.getBytes(StandardCharsets.UTF_8))) {
                return new Issued(tokens.serviceToken(service.getKey()), properties.serviceTokenLifetime().toSeconds());
            }
        }
        throw new ApiException(HttpStatus.UNAUTHORIZED, "UNKNOWN_SERVICE", "Unknown service or wrong secret");
    }
}
