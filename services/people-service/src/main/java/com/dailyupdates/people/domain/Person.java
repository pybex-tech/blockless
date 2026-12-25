package com.dailyupdates.people.domain;

import java.time.Instant;
import java.util.List;

import com.dailyupdates.common.mongo.NameSearch;
import com.dailyupdates.common.security.Role;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * @param phoneHash     used for sign-in and to block duplicates. Removed on deactivation, which frees the number
 * @param workEmailHash blocks duplicates inside one organisation. Both e-mail fields are null if there is none, and after deactivation
 */
@Document("people")
public record Person(
        @Id String id,
        String organisationId,
        String name,
        String nameLower,
        String phoneEncrypted,
        String phoneHash,
        Role role,
        String managerId,
        Status status,
        List<String> startingProjectIds,
        String workEmailEncrypted,
        String workEmailHash,
        Instant createdAt,
        @Version long version,
        int schemaVersion) {

    public enum Status {
        INVITED, ACTIVE, DEACTIVATED
    }

    public boolean maySignIn() {
        return status != Status.DEACTIVATED;
    }

    public Person activated() {
        return new Person(id, organisationId, name, nameLower, phoneEncrypted, phoneHash, role, managerId,
                Status.ACTIVE, startingProjectIds, workEmailEncrypted, workEmailHash, createdAt, version, schemaVersion);
    }

    public Person deactivated() {
        return new Person(id, organisationId, name, nameLower, phoneEncrypted, null, role, managerId,
                Status.DEACTIVATED, startingProjectIds, null, null, createdAt, version, schemaVersion);
    }

    public Person changed(String newName, Role newRole, String newManagerId) {
        return new Person(id, organisationId, newName, NameSearch.normalise(newName), phoneEncrypted, phoneHash,
                newRole, newManagerId, status, startingProjectIds, workEmailEncrypted, workEmailHash, createdAt, version, schemaVersion);
    }

    /** Both are null to remove it. */
    public Person withWorkEmail(String encrypted, String hash) {
        return new Person(id, organisationId, name, nameLower, phoneEncrypted, phoneHash, role, managerId, status,
                startingProjectIds, encrypted, hash, createdAt, version, schemaVersion);
    }
}
