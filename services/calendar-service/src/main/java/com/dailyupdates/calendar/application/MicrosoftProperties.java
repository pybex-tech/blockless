package com.dailyupdates.calendar.application;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** @param clientId empty means this installation has no Microsoft 365 */
@ConfigurationProperties("app.microsoft")
public record MicrosoftProperties(
        String clientId,
        String clientSecret,
        String redirectUri,
        String returnTo,
        String tenant,
        String teamsAppId,
        @DefaultValue("https://login.microsoftonline.com") String loginUrl,
        @DefaultValue("https://graph.microsoft.com") String graphUrl) {

    public MicrosoftProperties {
        if (!clientId.isBlank() && (clientSecret.isBlank() || redirectUri.isBlank())) {
            throw new IllegalArgumentException("Set MICROSOFT_CLIENT_SECRET and MICROSOFT_REDIRECT_URI, or leave out MICROSOFT_CLIENT_ID");
        }
    }

    public boolean isSetUp() {
        return !clientId.isBlank();
    }

    public boolean hasTeamsApp() {
        return isSetUp() && !teamsAppId.isBlank();
    }
}
