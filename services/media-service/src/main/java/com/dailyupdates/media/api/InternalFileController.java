package com.dailyupdates.media.api;

import java.util.List;

import com.dailyupdates.common.security.InternalCallers;
import com.dailyupdates.media.application.FileService;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** For updates-service only. The gateway has no route here, and app tokens are refused. */
@Hidden
@RestController
class InternalFileController {

    record Claim(@NotBlank String claimId, @NotBlank String organisationId, @NotBlank String personId,
                 @NotBlank String projectId, @NotEmpty List<@NotBlank String> fileIds) {
    }

    private final FileService files;

    InternalFileController(FileService files) {
        this.files = files;
    }

    @PostMapping("/internal/files/claim")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void claim(@AuthenticationPrincipal String caller, @Valid @RequestBody Claim claim) {
        InternalCallers.allowOnly(caller, InternalCallers.UPDATES);
        files.claim(claim.claimId(), claim.organisationId(), claim.personId(), claim.projectId(), claim.fileIds());
    }
}
