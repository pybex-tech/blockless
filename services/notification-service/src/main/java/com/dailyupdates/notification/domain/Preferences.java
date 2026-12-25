package com.dailyupdates.notification.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * Which push messages someone wants. The inbox always shows everything.
 *
 * @param teams whether to send the same ones to Microsoft Teams. Null means no
 */
@Document("preferences")
public record Preferences(@Id String personId, boolean tasks, boolean updates, boolean comments, boolean reminders,
                          Boolean teams) {

    public static Preferences everything(String personId) {
        return new Preferences(personId, true, true, true, true, false);
    }

    public boolean wantsTeams() {
        return Boolean.TRUE.equals(teams);
    }

    public boolean wants(Topic topic) {
        return switch (topic) {
            case TASKS -> tasks;
            case UPDATES -> updates;
            case COMMENTS -> comments;
            case REMINDERS -> reminders;
        };
    }
}
