package com.dailyupdates.common.directory;

import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.common.security.Role;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** What a service knows about a person, from Kafka. */
@Document("personCopies")
public record PersonCopy(@Id String id, String organisationId, String name, Role role, String managerId,
                         String status, long version) {

    public boolean isDeactivated() {
        return "DEACTIVATED".equals(status);
    }

    /** For checking what someone other than the caller may see. */
    CurrentPerson asCurrentPerson() {
        return new CurrentPerson(id, organisationId, role, null);
    }
}
