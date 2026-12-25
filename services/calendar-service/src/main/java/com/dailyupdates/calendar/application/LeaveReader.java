package com.dailyupdates.calendar.application;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.dailyupdates.calendar.application.Microsoft.Account;
import com.dailyupdates.calendar.application.Microsoft.MicrosoftException;
import com.dailyupdates.calendar.application.Microsoft.MicrosoftException.Kind;
import com.dailyupdates.calendar.application.Microsoft.Period;
import com.dailyupdates.calendar.domain.Connection;
import com.dailyupdates.calendar.domain.Connection.Source;

import org.springframework.stereotype.Component;

/** Reads leave from Outlook and Shifts. A company can approve only one of them, and then the other is simply left out. */
@Component
class LeaveReader {

    /** Microsoft can filter only on time off that lies fully inside a range, so this must fit the longest leave. */
    private static final Duration LONGEST_LEAVE = Duration.ofDays(200);
    /** Looking through every team is slow, and new schedules are rare. */
    private static final Duration LOOK_FOR_TEAMS_EVERY = Duration.ofDays(1);
    /** Not everyone has a mailbox, but we need only one that does. */
    private static final int MAILBOXES_TO_TRY = 20;
    /** If this many teams in a row refuse us, the permission itself is missing. */
    private static final int REFUSALS = 3;

    /** @param unreadable addresses of people whose calendar couldn't be read this time */
    record Outlook(Source source, Map<String, List<Period>> byAddress, Set<String> unreadable) {
    }

    record Shifts(Source source, Map<String, List<Period>> byAccount, List<String> teams, Instant teamsCheckedAt) {
    }

    private final Microsoft microsoft;

    LeaveReader(Microsoft microsoft) {
        this.microsoft = microsoft;
    }

    Outlook outlook(String tenantId, List<Account> accounts, Instant from, Instant to) {
        List<String> addresses = accounts.stream().map(Account::address).toList();
        Map<String, List<Period>> leave = new HashMap<>();
        // In a new order each time, so that a mailbox is found in the end even if few people have one
        List<Account> mailboxes = new ArrayList<>(accounts);
        Collections.shuffle(mailboxes);
        int mailbox = 0;
        for (int start = 0; start < addresses.size(); ) {
            List<String> some = addresses.subList(start, Math.min(start + Microsoft.MOST_SCHEDULES, addresses.size()));
            try {
                leave.putAll(microsoft.outOfOffice(tenantId, mailboxes.get(mailbox).id(), some, from, to));
                start += some.size();
            } catch (MicrosoftException e) {
                if (e.kind() == Kind.NOT_ALLOWED) {
                    return new Outlook(Source.NOT_ALLOWED, Map.of(), Set.of());
                }
                if (e.kind() != Kind.NOT_FOUND) {
                    throw e;
                }
                if (++mailbox == Math.min(MAILBOXES_TO_TRY, mailboxes.size())) {
                    return new Outlook(Source.NOT_USED, Map.of(), Set.of());
                }
            }
        }
        Set<String> unreadable = new HashSet<>(addresses);
        unreadable.removeAll(leave.keySet());
        return new Outlook(addresses.isEmpty() ? Source.NOT_USED : Source.WORKING, leave, unreadable);
    }

    Shifts shifts(Connection connection, Instant now, Instant from, Instant to) {
        boolean lookForTeams = connection.teamsCheckedAt() == null || connection.teamsCheckedAt().isBefore(now.minus(LOOK_FOR_TEAMS_EVERY));
        String tenantId = connection.tenantId();
        List<String> teams;
        try {
            teams = lookForTeams ? microsoft.teams(tenantId) : connection.shiftTeams();
        } catch (MicrosoftException e) {
            if (e.kind() != Kind.NOT_ALLOWED) {
                throw e;
            }
            return new Shifts(Source.NOT_ALLOWED, Map.of(), List.of(), null);
        }
        Map<String, List<Period>> leave = new HashMap<>();
        List<String> withSchedule = new ArrayList<>();
        int refusals = 0;
        for (String team : teams) {
            try {
                microsoft.timeOff(tenantId, team, from.minus(LONGEST_LEAVE), to.plus(LONGEST_LEAVE)).forEach((account, periods) ->
                        leave.computeIfAbsent(account, id -> new ArrayList<>()).addAll(periods));
                withSchedule.add(team);
            } catch (MicrosoftException e) {
                if (e.kind() == Kind.NOT_ALLOWED) {
                    if (++refusals >= REFUSALS && withSchedule.isEmpty()) {
                        break;
                    }
                } else if (e.kind() != Kind.NOT_FOUND) {
                    throw e;
                }
            }
        }
        if (withSchedule.isEmpty() && refusals > 0) {
            return new Shifts(Source.NOT_ALLOWED, Map.of(), List.of(), null);
        }
        return new Shifts(withSchedule.isEmpty() ? Source.NOT_USED : Source.WORKING, leave, withSchedule,
                lookForTeams ? now : connection.teamsCheckedAt());
    }
}
