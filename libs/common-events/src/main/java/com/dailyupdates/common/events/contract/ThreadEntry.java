package com.dailyupdates.common.events.contract;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Data on {@code updates.thread.v1}. Status, workDate and writtenAt are set only on UPDATE_POSTED.
 *
 * @param text    the note or comment. Not set on COMMENT_DELETED
 * @param fileIds attached files, which are deleted along with a comment
 */
public record ThreadEntry(
        String entryId,
        String taskId,
        String projectId,
        String status,
        LocalDate workDate,
        Instant writtenAt,
        String text,
        List<String> fileIds) {
}
