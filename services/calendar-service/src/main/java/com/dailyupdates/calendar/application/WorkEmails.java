package com.dailyupdates.calendar.application;

import java.util.Map;

/** Work e-mail addresses, which only people-service stores. */
public interface WorkEmails {

    /** By person. People without one are left out. */
    Map<String, String> of(String organisationId);
}
