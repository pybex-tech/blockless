package com.dailyupdates.notification.application;

import java.util.Optional;

/** Phone numbers, which only people-service stores. */
public interface Contacts {

    /** Empty if this person has been deactivated. */
    Optional<String> phoneOf(String personId);
}
