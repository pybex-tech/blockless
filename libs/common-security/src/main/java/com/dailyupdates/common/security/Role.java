package com.dailyupdates.common.security;

public enum Role {
    EMPLOYEE, MANAGER, ADMIN;

    public boolean canManagePeople() {
        return this != EMPLOYEE;
    }
}
