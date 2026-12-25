package com.dailyupdates.location.application;

import java.time.Instant;

import com.dailyupdates.location.domain.Position;
import com.dailyupdates.location.domain.Sharing;

public enum LocationState {
    /** There is a position to show. Its time tells how old it is. */
    SHARING,
    /** Sharing is on, but the phone hasn't sent anything today. */
    NO_POSITION,
    /** Turned off, or never allowed. */
    OFF,
    /** Nobody's location is shown outside work hours or on days off. */
    OUTSIDE_WORK_HOURS;

    /** The one place that decides whether a position may be shown. */
    static LocationState of(Sharing sharing, Position position, Instant endOfWork) {
        if (endOfWork == null) {
            return OUTSIDE_WORK_HOURS;
        }
        if (sharing == null || !sharing.on()) {
            return OFF;
        }
        return position == null || position.recordedAt().isBefore(sharing.changedAt()) ? NO_POSITION : SHARING;
    }
}
