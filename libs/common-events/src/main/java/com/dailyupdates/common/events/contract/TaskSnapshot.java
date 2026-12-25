package com.dailyupdates.common.events.contract;

import java.time.LocalDate;

/** Data on {@code work.task.v1}. The previous assignee is set only on TASK_ASSIGNED. */
public record TaskSnapshot(
        String id,
        String projectId,
        String name,
        String creatorId,
        String assigneeId,
        String previousAssigneeId,
        LocalDate dueDate,
        String status,
        long version) {
}
