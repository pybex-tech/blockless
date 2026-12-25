package com.dailyupdates.calendar.domain;

import java.time.Instant;
import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * An organisation's connection to its Microsoft 365. Without one there is no document.
 *
 * @param connectionId   new each time they connect, so a sync still running for an earlier one can't save anything
 * @param nextSyncAt     also keeps other copies of the service away while one is syncing
 * @param failures       how many times in a row it went wrong
 * @param problem        what went wrong last time. Null if all is well
 * @param notFound       people whose work e-mail Microsoft doesn't know
 * @param withoutEmail   how many people have no work e-mail here
 * @param shiftTeams     Microsoft teams that keep a schedule in Shifts
 * @param teamsCheckedAt when we last looked for more of those
 */
@Document("connections")
public record Connection(
        @Id String organisationId,
        String connectionId,
        String tenantId,
        String connectedBy,
        Instant connectedAt,
        Instant nextSyncAt,
        int failures,
        Problem problem,
        Instant lastSyncAt,
        Source outlook,
        Source shifts,
        int found,
        List<String> notFound,
        int withoutEmail,
        List<String> shiftTeams,
        Instant teamsCheckedAt) {

    public enum Problem {
        /** The company removed our app, or never approved it. */
        ACCESS_REMOVED,
        /** Our app may not look up people. */
        NOT_ALLOWED,
        /** Microsoft, or one of our own services, can't be reached or is too busy. We keep trying. */
        NOT_ANSWERING
    }

    /** What reading leave from Outlook or Shifts gave. */
    public enum Source {
        WORKING,
        /** This permission wasn't approved. */
        NOT_ALLOWED,
        /** There is nothing to read: nobody has a mailbox, or no team uses Shifts. */
        NOT_USED
    }

    public static Connection start(String organisationId, String connectionId, String tenantId, String personId, Instant now) {
        return new Connection(organisationId, connectionId, tenantId, personId, now, now, 0, null, null, null, null, 0, List.of(),
                0, List.of(), null);
    }
}
