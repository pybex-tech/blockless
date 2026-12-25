package com.dailyupdates.updates.application;

import java.util.List;

import com.dailyupdates.common.security.CurrentPerson;

/** Photos and files, which media-service looks after. */
public interface Files {

    /**
     * Attaches files, so they are no longer cleaned up as unused. Safe to repeat with the same claim ID.
     *
     * @throws com.dailyupdates.common.web.ApiException if one isn't this person's, isn't ready, or is already attached
     */
    void claim(CurrentPerson me, String claimId, String projectId, List<String> fileIds);
}
