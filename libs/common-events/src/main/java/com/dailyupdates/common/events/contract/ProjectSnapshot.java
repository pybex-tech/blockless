package com.dailyupdates.common.events.contract;

import java.util.List;

/** Data on {@code work.project.v1}. */
public record ProjectSnapshot(
        String id,
        String name,
        String managerId,
        String status,
        List<String> memberIds,
        long version) {
}
