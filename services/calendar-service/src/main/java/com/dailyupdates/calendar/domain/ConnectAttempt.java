package com.dailyupdates.calendar.domain;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * An admin is on Microsoft's pages, connecting their company.
 *
 * @param id           hash of the "state" that Microsoft hands back
 * @param nonce        must come back in the sign-in token
 * @param codeVerifier proves that the sign-in was started here (PKCE)
 * @param tenant       where they gave approval, according to the browser. Only a hint: the sign-in token decides
 */
@Document("connectAttempts")
public record ConnectAttempt(@Id String id, String organisationId, String personId, String nonce, String codeVerifier,
                             String tenant, Instant expiresAt) {
}
