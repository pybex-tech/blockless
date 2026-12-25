package com.dailyupdates.media.application;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.dailyupdates.common.directory.Directory;
import com.dailyupdates.common.mongo.Ids;
import com.dailyupdates.common.mongo.MongoTransactions;
import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.common.web.ApiException;
import com.dailyupdates.media.domain.FileType;
import com.dailyupdates.media.domain.StoredFile;
import com.dailyupdates.media.domain.StoredFile.Problem;
import com.dailyupdates.media.domain.StoredFile.Status;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class FileService {

    public static final long MAX_BYTES = 10 * 1024 * 1024;

    private static final Logger log = LoggerFactory.getLogger(FileService.class);
    private static final Duration LINK_LIFETIME = Duration.ofMinutes(5);
    private static final Duration LONGEST_SCAN = Duration.ofMinutes(1);
    private static final Duration KEEP_UNATTACHED = Duration.ofHours(24);

    public record NewFile(String projectId, String name, FileType type, long sizeBytes) {
    }

    /** Send the file to uploadUrl with PUT, with exactly these headers. */
    public record Upload(String id, String uploadUrl, Map<String, String> uploadHeaders, long expiresInSeconds) {
    }

    public record View(String id, String name, String contentType, long sizeBytes, Status status, Problem problem) {
    }

    public record Link(String url, long expiresInSeconds) {
    }

    private final MongoTemplate mongo;
    private final MongoTransactions transactions;
    private final Directory directory;
    private final Storage storage;
    private final VirusScanner scanner;
    private final Clock clock;

    FileService(MongoTemplate mongo, MongoTransactions transactions, Directory directory, Storage storage,
                VirusScanner scanner, Clock clock) {
        this.mongo = mongo;
        this.transactions = transactions;
        this.directory = directory;
        this.storage = storage;
        this.scanner = scanner;
        this.clock = clock;
    }

    /** Needs no Idempotency-Key: a repeat only leaves behind an empty entry, which is cleaned up. */
    public Upload start(CurrentPerson me, NewFile request) {
        if (directory.project(me, request.projectId()).isArchived()) {
            throw ApiException.conflict("PROJECT_ARCHIVED", "This project is archived");
        }
        StoredFile file = mongo.insert(new StoredFile(Ids.next(), me.organisationId(), request.projectId(), me.id(),
                request.name(), request.type(), request.sizeBytes(), Status.WAITING, null, null, null, clock.instant(), 1));
        return new Upload(file.id(), storage.uploadLink(file.uploadKey(), file.type(), file.sizeBytes(), LINK_LIFETIME),
                Map.of("Content-Type", file.type().contentType()), LINK_LIFETIME.toSeconds());
    }

    /** Checks and cleans an uploaded file. Safe to call again, also after a failure. */
    public View complete(CurrentPerson me, String fileId) {
        StoredFile file = mine(me, fileId);
        if (file.status() == Status.READY || file.status() == Status.REJECTED) {
            return view(file);
        }
        StoredFile scanning = mongo.findAndModify(Query.query(Criteria.where("_id").is(fileId).orOperator(
                        Criteria.where("status").is(Status.WAITING),
                        Criteria.where("status").is(Status.SCANNING).and("scanStartedAt").lt(clock.instant().minus(LONGEST_SCAN)))),
                Update.update("status", Status.SCANNING).set("scanStartedAt", clock.instant()),
                FindAndModifyOptions.options().returnNew(true), StoredFile.class);
        if (scanning == null) {
            throw ApiException.conflict("ALREADY_SCANNING", "This file is being checked. Try again in a moment");
        }
        try {
            byte[] uploaded = storage.read(file.uploadKey(), MAX_BYTES)
                    .orElseThrow(() -> ApiException.conflict("NOT_UPLOADED", "Upload the file first"));
            Optional<Problem> problem = checkAndSave(file, uploaded);
            storage.delete(file.uploadKey());
            return view(finish(scanning, problem.isEmpty() ? Status.READY : Status.REJECTED, problem.orElse(null)));
        } catch (ApiException e) {
            finish(scanning, Status.WAITING, null);
            throw e;
        } catch (RuntimeException e) {
            log.error("Could not check file {}", fileId, e);
            finish(scanning, Status.WAITING, null);
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "TRY_AGAIN_LATER", "This file can't be checked right now. Try again in a minute");
        }
    }

    public View get(CurrentPerson me, String fileId) {
        return view(visible(me, fileId));
    }

    public Link link(CurrentPerson me, String fileId) {
        StoredFile file = visible(me, fileId);
        if (file.status() != Status.READY) {
            throw ApiException.conflict("FILE_NOT_READY", "This file hasn't passed its checks");
        }
        return new Link(storage.downloadLink(file.key(), file.type(), file.name(), LINK_LIFETIME), LINK_LIFETIME.toSeconds());
    }

    public void delete(CurrentPerson me, String fileId) {
        mine(me, fileId);
        if (mongo.updateFirst(Query.query(Criteria.where("_id").is(fileId).and("claimId").isNull()),
                Update.update("status", Status.DELETED), StoredFile.class).getMatchedCount() == 0) {
            throw ApiException.conflict("FILE_ATTACHED", "This file is already part of an update or comment");
        }
    }

    /** Attaches files to one update or comment. Either all are attached or none. Safe to repeat with the same claim ID. */
    public void claim(String claimId, String organisationId, String personId, String projectId, List<String> fileIds) {
        transactions.run(() -> {
            for (String fileId : fileIds) {
                boolean claimed = mongo.updateFirst(Query.query(Criteria.where("_id").is(fileId)
                                .and("organisationId").is(organisationId).and("uploaderId").is(personId)
                                .and("projectId").is(projectId).and("status").is(Status.READY).and("claimId").in(null, claimId)),
                        Update.update("claimId", claimId), StoredFile.class).getMatchedCount() == 1;
                if (!claimed) {
                    throw ApiException.conflict("FILE_NOT_READY", "One of these files can't be attached");
                }
            }
        });
    }

    /** For files whose comment was deleted. */
    public void deleteAttached(String organisationId, List<String> fileIds) {
        mongo.updateMulti(Query.query(Criteria.where("_id").in(fileIds).and("organisationId").is(organisationId)),
                Update.update("status", Status.DELETED), StoredFile.class);
    }

    /** Removes deleted files, and ones never attached to anything. Several copies of the service can run this at once. */
    @Scheduled(fixedDelayString = "${app.clean-up-every:1m}", initialDelayString = "${app.clean-up-every:1m}")
    void cleanUp() {
        mongo.updateMulti(Query.query(Criteria.where("claimId").isNull().and("status").ne(Status.DELETED)
                        .and("createdAt").lt(clock.instant().minus(KEEP_UNATTACHED))),
                Update.update("status", Status.DELETED), StoredFile.class);
        for (StoredFile file : mongo.find(Query.query(Criteria.where("status").is(Status.DELETED)).limit(500), StoredFile.class)) {
            storage.delete(file.uploadKey());
            storage.delete(file.key());
            mongo.remove(file); // last, so a failure above is tried again
        }
    }

    private Optional<Problem> checkAndSave(StoredFile file, byte[] uploaded) {
        if (!scanner.isClean(uploaded)) {
            return Optional.of(Problem.VIRUS_FOUND);
        }
        try {
            storage.save(file.key(), file.type(), FileCleaner.clean(file.type(), uploaded));
            return Optional.empty();
        } catch (FileCleaner.UnreadableFileException e) {
            log.info("File {} is not a readable {}: {}", file.id(), file.type(), e.getMessage());
            return Optional.of(Problem.NOT_WHAT_IT_CLAIMS);
        }
    }

    /** Doesn't overwrite the result of someone who took over, or a file deleted in the meantime. */
    private StoredFile finish(StoredFile scanning, Status status, Problem problem) {
        StoredFile saved = mongo.findAndModify(Query.query(Criteria.where("_id").is(scanning.id()).and("status").is(Status.SCANNING)
                        .and("scanStartedAt").is(scanning.scanStartedAt())),
                Update.update("status", status).set("problem", problem),
                FindAndModifyOptions.options().returnNew(true), StoredFile.class);
        if (saved == null) {
            throw ApiException.notFound("File");
        }
        return saved;
    }

    private StoredFile mine(CurrentPerson me, String fileId) {
        StoredFile file = find(me, fileId);
        if (!file.uploaderId().equals(me.id())) {
            throw ApiException.notFound("File");
        }
        return file;
    }

    /** Before it is attached, only the person who uploaded a file can see it. */
    private StoredFile visible(CurrentPerson me, String fileId) {
        StoredFile file = find(me, fileId);
        if (file.claimId() == null) {
            return mine(me, fileId);
        }
        try {
            directory.project(me, file.projectId());
        } catch (ApiException e) {
            throw ApiException.notFound("File");
        }
        return file;
    }

    private StoredFile find(CurrentPerson me, String fileId) {
        StoredFile file = mongo.findById(fileId, StoredFile.class);
        if (file == null || file.status() == Status.DELETED || !file.organisationId().equals(me.organisationId())) {
            throw ApiException.notFound("File");
        }
        return file;
    }

    private static View view(StoredFile file) {
        return new View(file.id(), file.name(), file.type().contentType(), file.sizeBytes(), file.status(), file.problem());
    }
}
