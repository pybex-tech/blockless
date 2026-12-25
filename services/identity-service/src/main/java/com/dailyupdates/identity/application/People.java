package com.dailyupdates.identity.application;

import java.util.Optional;

import com.dailyupdates.common.security.Role;

/** What identity-service needs from people-service. */
public interface People {

    record Person(String id, String organisationId, String name, Role role) {
    }

    /** Finds someone who may sign in. */
    Optional<Person> findByPhone(String phone);

    /** Marks an invited person active. Empty if they have been deactivated since. */
    Optional<Person> activate(String personId);
}
