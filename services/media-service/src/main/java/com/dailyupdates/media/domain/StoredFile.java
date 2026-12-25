package com.dailyupdates.media.domain;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * @param claimId       what it is attached to: one update or comment. Null until then
 * @param scanStartedAt lets another attempt take over if a scan was cut short
 */
@Document("files")
public record StoredFile(
        @Id String id,
        String organisationId,
        String projectId,
        String uploaderId,
        String name,
        FileType type,
        long sizeBytes,
        Status status,
        Problem problem,
        String claimId,
        Instant scanStartedAt,
        Instant createdAt,
        int schemaVersion) {

    public enum Status {
        WAITING, SCANNING, READY, REJECTED,
        /** Hidden from everyone, and removed from storage soon after. */
        DELETED
    }

    public enum Problem {
        VIRUS_FOUND, NOT_WHAT_IT_CLAIMS
    }

    /** Where the phone uploads to. Never served, because it hasn't been checked. */
    public String uploadKey() {
        return "uploads/" + organisationId + "/" + id;
    }

    /** Where the checked and cleaned copy is kept. No upload link ever points here, so it can't be swapped afterwards. */
    public String key() {
        return "files/" + organisationId + "/" + id;
    }
}
