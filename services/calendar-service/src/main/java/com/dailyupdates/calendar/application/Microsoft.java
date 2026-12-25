package com.dailyupdates.calendar.application;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Everything we ask of Microsoft 365. All methods may throw {@link MicrosoftException}. */
public interface Microsoft {

    /** @param address the one their mailbox uses, which can differ from the one they sign in with */
    record Account(String id, String address) {
    }

    record Period(Instant start, Instant end) {
    }

    /** Where an admin approves our access for the whole company. */
    URI approvalPage(String state);

    URI signInPage(String tenant, String state, String nonce, String codeChallenge);

    /**
     * Finishes the sign-in and checks the token.
     *
     * @return the ID of the company they are an admin of. Empty if they aren't an admin there
     */
    Optional<String> companyOf(String tenant, String code, String codeVerifier, String nonce);

    /** By e-mail address. Addresses Microsoft doesn't know are left out. */
    Map<String, Account> accounts(String tenantId, Collection<String> emails);

    /**
     * When up to {@value #MOST_SCHEDULES} people are "out of office" in Outlook, by address. Someone whose calendar can't be read
     * now is left out.
     *
     * @param mailbox an account with a mailbox, which Microsoft wants to ask on behalf of. NOT_FOUND if it has none
     */
    Map<String, List<Period>> outOfOffice(String tenantId, String mailbox, List<String> addresses, Instant from, Instant to);

    int MOST_SCHEDULES = 20;

    List<String> teams(String tenantId);

    /** Time off in Shifts that the team can see, by account ID. NOT_FOUND if this team has no schedule. */
    Map<String, List<Period>> timeOff(String tenantId, String teamId, Instant from, Instant to);

    /** NOT_FOUND or NOT_ALLOWED if this person doesn't have our Teams app. */
    void alert(String tenantId, String accountId, String title, String body);

    class MicrosoftException extends RuntimeException {

        public enum Kind {
            ACCESS_REMOVED, NOT_ALLOWED, NOT_FOUND, REFUSED, NOT_ANSWERING
        }

        private final Kind kind;
        private final Duration retryAfter;

        public MicrosoftException(Kind kind, String message, Duration retryAfter) {
            super(message);
            this.kind = kind;
            this.retryAfter = retryAfter;
        }

        public MicrosoftException(Kind kind, String message) {
            this(kind, message, null);
        }

        public Kind kind() {
            return kind;
        }

        /** How long Microsoft asked us to wait. May be null. */
        public Duration retryAfter() {
            return retryAfter;
        }
    }
}
