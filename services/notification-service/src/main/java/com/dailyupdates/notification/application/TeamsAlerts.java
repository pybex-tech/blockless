package com.dailyupdates.notification.application;

/** Alerts in Microsoft Teams. calendar-service sends them, because it holds the connection to Microsoft. */
public interface TeamsAlerts {

    /** False if this person can't be reached in Teams, so trying again won't help. */
    boolean send(String personId, String title, String body);
}
