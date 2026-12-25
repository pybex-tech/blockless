package com.dailyupdates.common.directory;

import com.dailyupdates.common.events.EventEnvelope;

/** Declare one as a bean to do more with people events than keep the copy. Runs in the same transaction, once per event. */
public interface PersonEventHandler {

    /** @param person the latest known details, which may be newer than the event's */
    void handle(EventEnvelope event, PersonCopy person);
}
