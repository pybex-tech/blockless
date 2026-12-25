package com.dailyupdates.common.security;

import java.security.Principal;

/** The signed-in person, read from the access token. */
public record CurrentPerson(String id, String organisationId, Role role, String sessionId) implements Principal {

    public boolean isAdmin() {
        return role == Role.ADMIN;
    }

    public boolean isManager() {
        return role == Role.MANAGER;
    }

    @Override
    public String getName() {
        return id;
    }
}
