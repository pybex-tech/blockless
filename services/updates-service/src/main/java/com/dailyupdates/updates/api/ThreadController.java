package com.dailyupdates.updates.api;

import java.util.List;

import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.common.web.Page;
import com.dailyupdates.updates.application.ThreadService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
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
@RequestMapping("/v1/threads/{taskId}")
class ThreadController {

    record AddComment(@Size(max = 2000) String text, @Size(max = 10) List<@NotBlank String> fileIds) {
    }

    private final ThreadService threads;

    ThreadController(ThreadService threads) {
        this.threads = threads;
    }

    @GetMapping
    Page<ThreadService.View> list(@AuthenticationPrincipal CurrentPerson me, @PathVariable String taskId,
                                  @RequestParam(required = false) String cursor,
                                  @RequestParam(defaultValue = "50") @Min(1) @Max(100) int limit) {
        return threads.list(me, taskId, cursor, limit);
    }

    @PostMapping("/comments")
    @ResponseStatus(HttpStatus.CREATED)
    ThreadService.View comment(@AuthenticationPrincipal CurrentPerson me, @PathVariable String taskId,
                               @RequestHeader(name = "Idempotency-Key", required = false) String key,
                               @Valid @RequestBody AddComment request) {
        return threads.comment(me, key, new ThreadService.NewComment(taskId, Input.text(request.text()), Input.list(request.fileIds())));
    }

    @DeleteMapping("/comments/{commentId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteComment(@AuthenticationPrincipal CurrentPerson me, @PathVariable String taskId, @PathVariable String commentId) {
        threads.deleteComment(me, taskId, commentId);
    }
}
