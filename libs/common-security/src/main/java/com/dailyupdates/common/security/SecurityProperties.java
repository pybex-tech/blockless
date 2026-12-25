package com.dailyupdates.common.security;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param issuer      who must have signed the token
 * @param jwksUri     where to read the public signing keys
 * @param publicPaths paths that need no token
 */
@ConfigurationProperties("app.security")
public record SecurityProperties(
        @DefaultValue("https://identity.daily-updates") String issuer,
        String jwksUri,
        @DefaultValue List<String> publicPaths) {
}
