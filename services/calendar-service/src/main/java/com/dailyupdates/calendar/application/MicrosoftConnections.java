package com.dailyupdates.calendar.application;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import com.dailyupdates.calendar.application.Microsoft.MicrosoftException;
import com.dailyupdates.calendar.domain.ConnectAttempt;
import com.dailyupdates.calendar.domain.Connection;
import com.dailyupdates.calendar.domain.PersonDays;
import com.dailyupdates.common.directory.Directory;
import com.dailyupdates.common.directory.PersonCopy;
import com.dailyupdates.common.mongo.Ids;
import com.dailyupdates.common.mongo.MongoTransactions;
import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.common.security.Permissions;
import com.dailyupdates.common.web.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Connects an organisation to its Microsoft 365. An admin starts in the app, approves access on Microsoft's page, signs in
 * there, and ends up in the app again, which then calls {@link #finish}.
 *
 * <p>Two things must be certain, or one company could read another's calendars. The sign-in shows which company they are an
 * admin of, as Microsoft says never to trust the one named in the browser's address. And only the person who started can
 * finish, so nobody can be tricked into connecting their company to someone else's organisation by opening a link.
 */
@Service
public class MicrosoftConnections {

    private static final Logger log = LoggerFactory.getLogger(MicrosoftConnections.class);
    private static final Duration TIME_TO_CONNECT = Duration.ofMinutes(15);
    private static final Pattern TENANT_ID = Pattern.compile("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");

    /** @param signInUrl to open in the phone's browser */
    public record Started(URI signInUrl, Instant expiresAt) {
    }

    public record Named(String id, String name) {
    }

    /**
     * @param available              false if this installation has no Microsoft 365 set up
     * @param problem                null if the last sync went well
     * @param peopleFound            people whose leave we can look up
     * @param peopleNotFound         people whose work e-mail Microsoft doesn't know
     * @param peopleWithoutWorkEmail how many still need one here
     * @param teamsAlerts            whether people can choose to get alerts in Teams
     */
    public record Status(boolean available, boolean connected, Named connectedBy, Instant connectedAt, Instant lastSyncAt,
                         Connection.Problem problem, Connection.Source outlook, Connection.Source shifts, int peopleFound,
                         List<Named> peopleNotFound, int peopleWithoutWorkEmail, boolean teamsAlerts) {
    }

    private final MongoTemplate mongo;
    private final MongoTransactions transactions;
    private final Microsoft microsoft;
    private final MicrosoftProperties properties;
    private final CalendarEvents events;
    private final Directory directory;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    MicrosoftConnections(MongoTemplate mongo, MongoTransactions transactions, Microsoft microsoft, MicrosoftProperties properties,
                         CalendarEvents events, Directory directory, Clock clock) {
        this.mongo = mongo;
        this.transactions = transactions;
        this.microsoft = microsoft;
        this.properties = properties;
        this.events = events;
        this.directory = directory;
        this.clock = clock;
    }

    public Status status(CurrentPerson me) {
        requireAdmin(me);
        Connection connection = mongo.findById(me.organisationId(), Connection.class);
        if (connection == null) {
            return new Status(properties.isSetUp(), false, null, null, null, null, null, null, 0, List.of(), 0, false);
        }
        List<Named> notFound = directory.people(connection.notFound()).values().stream().map(MicrosoftConnections::named).toList();
        PersonCopy connectedBy = directory.person(me.organisationId(), connection.connectedBy());
        return new Status(properties.isSetUp(), true, connectedBy == null ? null : named(connectedBy), connection.connectedAt(),
                connection.lastSyncAt(), connection.problem(), connection.outlook(), connection.shifts(), connection.found(), notFound,
                connection.withoutEmail(), properties.hasTeamsApp());
    }

    public Started start(CurrentPerson me) {
        requireAdmin(me);
        if (!properties.isSetUp()) {
            throw ApiException.conflict("MICROSOFT_NOT_SET_UP", "Microsoft 365 is not set up on this server");
        }
        requireNotConnected(me);
        String state = secret();
        Instant expiresAt = now().plus(TIME_TO_CONNECT);
        mongo.insert(new ConnectAttempt(sha256(state), me.organisationId(), me.id(), secret(), secret(), null, expiresAt));
        return new Started(microsoft.approvalPage(state), expiresAt);
    }

    /** Microsoft sent the browser back. Returns where it goes next. Anyone can call this, so it decides nothing. */
    public URI comeBack(String state, String code, String tenant, String error) {
        if (code != null) {
            return app("code", code, state);
        }
        if (error == null && state != null && tenant != null && TENANT_ID.matcher(tenant).matches()) {
            ConnectAttempt attempt = mongo.findAndModify(Query.query(Criteria.where("_id").is(sha256(state)).and("expiresAt").gt(now())),
                    Update.update("tenant", tenant), ConnectAttempt.class);
            if (attempt != null) {
                return microsoft.signInPage(tenant, state, attempt.nonce(), sha256(attempt.codeVerifier()));
            }
        }
        return app("error", error == null ? "MICROSOFT_LINK_EXPIRED" : "MICROSOFT_DECLINED", state);
    }

    public Status finish(CurrentPerson me, String state, String code) {
        requireAdmin(me);
        requireNotConnected(me);
        ConnectAttempt attempt = mongo.findAndRemove(Query.query(Criteria.where("_id").is(sha256(state)).and("personId").is(me.id())
                .and("organisationId").is(me.organisationId()).and("expiresAt").gt(now())), ConnectAttempt.class);
        if (attempt == null || attempt.tenant() == null) {
            throw ApiException.conflict("MICROSOFT_LINK_EXPIRED", "This took too long or was already used. Start again");
        }
        String tenantId = companyOf(attempt, code).orElseThrow(() -> ApiException.notAllowed("MICROSOFT_ADMIN_NEEDED",
                "Sign in to Microsoft as a Global Administrator or Privileged Role Administrator"));
        try {
            mongo.insert(Connection.start(me.organisationId(), Ids.next(), tenantId, me.id(), now()));
        } catch (DuplicateKeyException e) {
            requireNotConnected(me);
            throw ApiException.conflict("MICROSOFT_ALREADY_USED", "This company's Microsoft 365 is connected to another organisation");
        }
        return status(me);
    }

    /** Forgets everything read from Microsoft. The company's own administrator can also remove our app there. */
    public void disconnect(CurrentPerson me) {
        requireAdmin(me);
        transactions.run(() -> {
            Connection connection = mongo.findAndRemove(byOrganisation("_id", me), Connection.class);
            if (connection == null) {
                throw ApiException.notFound("Connection");
            }
            for (PersonDays days : mongo.find(byOrganisation("organisationId", me), PersonDays.class)) {
                PersonDays emptied = mongo.save(new PersonDays(days.personId(), days.organisationId(), null, List.of(), days.version()));
                if (!days.dates().isEmpty()) {
                    events.person(emptied, me.id());
                }
            }
        });
    }

    private Optional<String> companyOf(ConnectAttempt attempt, String code) {
        try {
            return microsoft.companyOf(attempt.tenant(), code, attempt.codeVerifier(), attempt.nonce());
        } catch (MicrosoftException e) {
            log.warn("Could not finish a sign-in to Microsoft: {}", e.getMessage());
            throw e.kind() == MicrosoftException.Kind.NOT_ANSWERING
                    ? new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "TRY_AGAIN_LATER", "Microsoft is not answering. Start again later")
                    : ApiException.conflict("MICROSOFT_SIGN_IN_FAILED", "Signing in to Microsoft didn't work. Start again");
        }
    }

    private URI app(String name, String value, String state) {
        return UriComponentsBuilder.fromUriString(properties.returnTo()).queryParam(name, "{value}").queryParam("state", "{state}")
                .encode().buildAndExpand(value, state == null ? "" : state).toUri();
    }

    private void requireNotConnected(CurrentPerson me) {
        if (mongo.exists(byOrganisation("_id", me), Connection.class)) {
            throw ApiException.conflict("ALREADY_CONNECTED", "Microsoft 365 is already connected. Disconnect it first");
        }
    }

    private static void requireAdmin(CurrentPerson me) {
        if (!Permissions.canChangeCalendar(me)) {
            throw ApiException.notAllowed("NOT_ALLOWED", "Only admins can manage the connection to Microsoft 365");
        }
    }

    private static Query byOrganisation(String field, CurrentPerson me) {
        return Query.query(Criteria.where(field).is(me.organisationId()));
    }

    private static Named named(PersonCopy person) {
        return new Named(person.id(), person.name());
    }

    private String secret() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String sha256(String text) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }
}
