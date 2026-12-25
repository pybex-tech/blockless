package com.dailyupdates.common.clients;

/** Gives this service a short-lived token for calling another one's /internal endpoints. */
@FunctionalInterface
public interface ServiceTokens {

    String current();
}
