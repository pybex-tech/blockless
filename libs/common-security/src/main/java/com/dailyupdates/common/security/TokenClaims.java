package com.dailyupdates.common.security;

public final class TokenClaims {

    public static final String ORGANISATION = "org";
    public static final String ROLE = "role";
    public static final String SESSION = "sid";

    /** Audience of tokens issued to the app. */
    public static final String APP_AUDIENCE = "daily-updates";
    /** Audience of tokens services use to call each other's /internal endpoints. */
    public static final String INTERNAL_AUDIENCE = "daily-updates-internal";

    private TokenClaims() {
    }
}
