package com.dailyupdates.updates.api;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.common.web.Page;
import com.dailyupdates.updates.application.UpdateService;
import com.dailyupdates.updates.domain.Entry.Status;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/updates")
class UpdateController {

    /** @param writtenAt when the person wrote it, if that was earlier because they were offline */
    record PostUpdate(@NotBlank String taskId, @NotNull Status status, @Size(max = 2000) String note,
                      @Size(max = 10) List<@NotBlank String> fileIds, Instant writtenAt) {
    }

    private final UpdateService updates;

    UpdateController(UpdateService updates) {
        this.updates = updates;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    UpdateService.View post(@AuthenticationPrincipal CurrentPerson me,
                            @RequestHeader(name = "Idempotency-Key", required = false) String key,
                            @Valid @RequestBody PostUpdate request) {
        return updates.post(me, key, new UpdateService.NewUpdate(request.taskId(), request.status(),
                Input.text(request.note()), Input.list(request.fileIds()), request.writtenAt()));
    }

    @GetMapping
    Page<UpdateService.View> list(@AuthenticationPrincipal CurrentPerson me,
                                  @RequestParam(required = false) String personId,
                                  @RequestParam(required = false) String projectId,
                                  @RequestParam(required = false) Status status,
                                  @RequestParam(required = false) LocalDate date,
                                  @RequestParam(required = false) LocalDate from,
                                  @RequestParam(required = false) LocalDate to,
                                  @RequestParam(required = false) String cursor,
                                  @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        return updates.list(me, new UpdateService.Filter(personId, projectId, status,
                date == null ? from : date, date == null ? to : date), cursor, limit);
    }

    @GetMapping("/{updateId}")
    UpdateService.View get(@AuthenticationPrincipal CurrentPerson me, @PathVariable String updateId) {
        return updates.get(me, updateId);
    }
}
