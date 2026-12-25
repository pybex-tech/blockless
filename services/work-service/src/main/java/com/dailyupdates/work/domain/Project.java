package com.dailyupdates.work.domain;

import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

import com.dailyupdates.common.mongo.NameSearch;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.mapping.Document;

@Document("projects")
public record Project(
        @Id String id,
        String organisationId,
        String name,
        String nameLower,
        String description,
        String managerId,
        Status status,
        List<Member> members,
        Instant createdAt,
        @Version long version,
        int schemaVersion) {

    public enum Status {
        ACTIVE, ARCHIVED
    }

    public record Member(String personId, Instant addedAt) {
    }

    public boolean hasMember(String personId) {
        return members.stream().anyMatch(member -> member.personId().equals(personId));
    }

    /** Members and the project's manager can all be given tasks. */
    public boolean includes(String personId) {
        return personId.equals(managerId) || hasMember(personId);
    }

    public List<String> memberIds() {
        return members.stream().map(Member::personId).toList();
    }

    public Project changed(String newName, String newDescription, String newManagerId, Status newStatus) {
        return new Project(id, organisationId, newName, NameSearch.normalise(newName), newDescription, newManagerId,
                newStatus, members, createdAt, version, schemaVersion);
    }

    public Project with(String personId, Instant now) {
        return withMembers(Stream.concat(members.stream(), Stream.of(new Member(personId, now))).toList());
    }

    public Project without(String personId) {
        return withMembers(members.stream().filter(member -> !member.personId().equals(personId)).toList());
    }

    private Project withMembers(List<Member> newMembers) {
        return new Project(id, organisationId, name, nameLower, description, managerId, status, newMembers, createdAt,
                version, schemaVersion);
    }
}
