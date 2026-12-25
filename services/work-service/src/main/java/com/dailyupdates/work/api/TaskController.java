package com.dailyupdates.work.api;

import java.time.LocalDate;

import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.work.application.TaskService;
import com.dailyupdates.work.domain.Task.Status;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/tasks")
class TaskController {

    record CreateTask(@NotBlank String projectId, @NotBlank @Size(max = 200) String name,
                      @Size(max = 5000) String details, @NotBlank String assigneeId, @NotNull LocalDate dueDate) {
    }

    record EditTask(@Pattern(regexp = ".*\\S.*", message = "must not be blank") @Size(max = 200) String name,
                    @Size(max = 5000) String details, LocalDate dueDate) {
    }

    record Reassign(@NotBlank String assigneeId) {
    }

    private final TaskService tasks;

    TaskController(TaskService tasks) {
        this.tasks = tasks;
    }

    @GetMapping
    TaskService.TaskPage list(@AuthenticationPrincipal CurrentPerson me,
                              @RequestParam(required = false) String assigneeId,
                              @RequestParam(required = false) String projectId,
                              @RequestParam(required = false) Status status,
                              @RequestParam(required = false) LocalDate dueBefore,
                              @RequestParam(required = false) String cursor,
                              @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        return tasks.list(me, new TaskService.Filter(assigneeId, projectId, status, dueBefore), cursor, limit);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    TaskService.View create(@AuthenticationPrincipal CurrentPerson me,
                            @RequestHeader(name = "Idempotency-Key", required = false) String key,
                            @Valid @RequestBody CreateTask request) {
        return tasks.create(me, key, new TaskService.NewTask(request.projectId(), request.name(), request.details(),
                request.assigneeId(), request.dueDate()));
    }

    @GetMapping("/{taskId}")
    TaskService.View get(@AuthenticationPrincipal CurrentPerson me, @PathVariable String taskId) {
        return tasks.get(me, taskId);
    }

    @PatchMapping("/{taskId}")
    TaskService.View edit(@AuthenticationPrincipal CurrentPerson me, @PathVariable String taskId,
                          @RequestHeader(name = "If-Match", required = false) String ifMatch,
                          @Valid @RequestBody EditTask request) {
        return tasks.edit(me, taskId, ifMatch, request.name(), request.details(), request.dueDate());
    }

    @PutMapping("/{taskId}/assignee")
    TaskService.View reassign(@AuthenticationPrincipal CurrentPerson me, @PathVariable String taskId,
                              @RequestHeader(name = "If-Match", required = false) String ifMatch,
                              @Valid @RequestBody Reassign request) {
        return tasks.reassign(me, taskId, ifMatch, request.assigneeId());
    }

    @DeleteMapping("/{taskId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancel(@AuthenticationPrincipal CurrentPerson me, @PathVariable String taskId) {
        tasks.cancel(me, taskId);
    }
}
