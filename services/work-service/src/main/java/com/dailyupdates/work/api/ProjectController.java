package com.dailyupdates.work.api;

import java.util.List;

import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.common.web.Page;
import com.dailyupdates.work.application.ProjectService;
import com.dailyupdates.work.domain.Project.Status;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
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
@RequestMapping("/v1/projects")
class ProjectController {

    record CreateProject(@NotBlank @Size(max = 100) String name, @Size(max = 2000) String description,
                         @NotBlank String managerId, @Size(max = 200) List<@NotBlank String> memberIds) {
    }

    record ChangeProject(@Pattern(regexp = ".*\\S.*", message = "must not be blank") @Size(max = 100) String name,
                         @Size(max = 2000) String description, String managerId, Status status) {
    }

    record Members(List<ProjectService.MemberView> items) {
    }

    private final ProjectService projects;

    ProjectController(ProjectService projects) {
        this.projects = projects;
    }

    @GetMapping
    Page<ProjectService.Summary> list(@AuthenticationPrincipal CurrentPerson me,
                                      @RequestParam(required = false) String q,
                                      @RequestParam(defaultValue = "ACTIVE") Status status,
                                      @RequestParam(required = false) String cursor,
                                      @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        return projects.list(me, q, status, cursor, limit);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    ProjectService.Created create(@AuthenticationPrincipal CurrentPerson me,
                                  @RequestHeader(name = "Idempotency-Key", required = false) String key,
                                  @Valid @RequestBody CreateProject request) {
        return projects.create(me, key, new ProjectService.NewProject(request.name(), request.description(),
                request.managerId(), request.memberIds()));
    }

    @GetMapping("/{projectId}")
    ProjectService.Details get(@AuthenticationPrincipal CurrentPerson me, @PathVariable String projectId) {
        return projects.get(me, projectId);
    }

    @PatchMapping("/{projectId}")
    ProjectService.Details change(@AuthenticationPrincipal CurrentPerson me, @PathVariable String projectId,
                                  @RequestHeader(name = "If-Match", required = false) String ifMatch,
                                  @Valid @RequestBody ChangeProject request) {
        return projects.change(me, projectId, ifMatch, request.name(), request.description(), request.managerId(),
                request.status());
    }

    @GetMapping("/{projectId}/members")
    Members members(@AuthenticationPrincipal CurrentPerson me, @PathVariable String projectId) {
        return new Members(projects.members(me, projectId));
    }

    @PutMapping("/{projectId}/members/{personId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void addMember(@AuthenticationPrincipal CurrentPerson me, @PathVariable String projectId, @PathVariable String personId) {
        projects.addMember(me, projectId, personId);
    }

    @DeleteMapping("/{projectId}/members/{personId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void removeMember(@AuthenticationPrincipal CurrentPerson me, @PathVariable String projectId, @PathVariable String personId) {
        projects.removeMember(me, projectId, personId);
    }
}
