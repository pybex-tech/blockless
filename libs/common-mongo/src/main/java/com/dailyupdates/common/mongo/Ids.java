package com.dailyupdates.common.mongo;

import com.github.f4b6a3.uuid.UuidCreator;

public final class Ids {

    private Ids() {
    }

    /** UUIDv7: unique, and sorts by creation time. */
    public static String next() {
        return UuidCreator.getTimeOrderedEpoch().toString();
    }
}
