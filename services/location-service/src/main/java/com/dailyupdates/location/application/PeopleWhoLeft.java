package com.dailyupdates.location.application;

import com.dailyupdates.common.directory.PersonCopy;
import com.dailyupdates.common.directory.PersonEventHandler;
import com.dailyupdates.common.events.EventEnvelope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Someone who was deactivated can't turn sharing off or delete their history any more, so it is done for them. */
@Component
class PeopleWhoLeft implements PersonEventHandler {

    private static final Logger log = LoggerFactory.getLogger(PeopleWhoLeft.class);

    private final SharingService sharing;

    PeopleWhoLeft(SharingService sharing) {
        this.sharing = sharing;
    }

    @Override
    public void handle(EventEnvelope event, PersonCopy person) {
        if (!person.isDeactivated()) {
            return;
        }
        sharing.turnOff(person.id());
        // MongoDB can't change a time series inside a transaction
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                Thread.startVirtualThread(() -> forget(person.id()));
            }
        });
    }

    private void forget(String personId) {
        try {
            sharing.removeLive(personId);
            sharing.deleteHistory(personId);
        } catch (RuntimeException e) {
            log.error("Could not delete the location history of {}. It expires by itself within 30 days", personId, e);
        }
    }
}
