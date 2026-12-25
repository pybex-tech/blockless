package com.dailyupdates.people.application;

import com.dailyupdates.common.events.Outbox;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.events.contract.OrganisationSnapshot;
import com.dailyupdates.common.events.contract.PersonSnapshot;
import com.dailyupdates.people.domain.Organisation;
import com.dailyupdates.people.domain.Person;
import org.springframework.stereotype.Component;

@Component
class PeopleEvents {

    private final Outbox outbox;

    PeopleEvents(Outbox outbox) {
        this.outbox = outbox;
    }

    void person(String type, Person person, String actorId) {
        outbox.publish(Topics.PERSON, person.id(), type, person.organisationId(), actorId,
                new PersonSnapshot(person.id(), person.name(), person.role().name(), person.managerId(),
                        person.status().name(), person.startingProjectIds(), person.version()));
    }

    void organisation(Organisation organisation, String actorId) {
        outbox.publish(Topics.ORGANISATION, organisation.id(), "ORGANISATION_CHANGED", organisation.id(), actorId,
                new OrganisationSnapshot(organisation.id(), organisation.name(), organisation.timeZone(),
                        organisation.workingDays(), organisation.workStartsAt(), organisation.workEndsAt(),
                        organisation.reminderAt(), organisation.version()));
    }
}
