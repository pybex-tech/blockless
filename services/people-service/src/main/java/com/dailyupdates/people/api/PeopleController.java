package com.dailyupdates.people.api;

import java.util.List;

import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.common.security.Role;
import com.dailyupdates.common.web.Page;
import com.dailyupdates.people.application.PeopleService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/people")
class PeopleController {

    private static final String EMAIL = "[^\\s@]+@[^\\s@]+\\.[^\\s@]+";

    /** @param workEmail their Microsoft 365 account, if they have one. Leave is read from it */
    record AddPerson(@NotBlank @Size(max = 100) String name,
                     @NotBlank @Pattern(regexp = "\\+[1-9]\\d{7,14}", message = "must look like +915550107736") String phone,
                     @NotNull Role role,
                     String managerId,
                     @Size(max = 50) List<@NotBlank String> projectIds,
                     @Pattern(regexp = EMAIL, message = "must be an e-mail address") @Size(max = 254) String workEmail) {
    }

    record ChangePerson(@Pattern(regexp = ".*\\S.*", message = "must not be blank") @Size(max = 100) String name,
                        Role role, String managerId,
                        @Pattern(regexp = "|" + EMAIL, message = "must be an e-mail address") @Size(max = 254) String workEmail) {
    }

    private final PeopleService people;

    PeopleController(PeopleService people) {
        this.people = people;
    }

    @GetMapping("/me")
    PeopleService.Details me(@AuthenticationPrincipal CurrentPerson me) {
        return people.get(me, me.id());
    }

    @GetMapping
    Page<PeopleService.Summary> list(@AuthenticationPrincipal CurrentPerson me,
                                     @RequestParam(required = false) String q,
                                     @RequestParam(required = false) Role role,
                                     @RequestParam(required = false) String managerId,
                                     @RequestParam(required = false) String cursor,
                                     @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        return people.list(me, q, role, managerId, cursor, limit);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    PeopleService.Created add(@AuthenticationPrincipal CurrentPerson me,
                              @RequestHeader(name = "Idempotency-Key", required = false) String key,
                              @Valid @RequestBody AddPerson request) {
        return people.add(me, key, new PeopleService.NewPerson(request.name(), request.phone(), request.role(),
                request.managerId(), request.projectIds(), request.workEmail()));
    }

    @GetMapping("/{personId}")
    PeopleService.Details get(@AuthenticationPrincipal CurrentPerson me, @PathVariable String personId) {
        return people.get(me, personId);
    }

    @PatchMapping("/{personId}")
    PeopleService.Details change(@AuthenticationPrincipal CurrentPerson me, @PathVariable String personId,
                                 @RequestHeader(name = "If-Match", required = false) String ifMatch,
                                 @Valid @RequestBody ChangePerson request) {
        return people.change(me, personId, ifMatch, request.name(), request.role(), request.managerId(), request.workEmail());
    }

    @PostMapping("/{personId}/invite")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void inviteAgain(@AuthenticationPrincipal CurrentPerson me, @PathVariable String personId) {
        people.inviteAgain(me, personId);
    }

    @PostMapping("/{personId}/deactivate")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deactivate(@AuthenticationPrincipal CurrentPerson me, @PathVariable String personId) {
        people.deactivate(me, personId);
    }
}
