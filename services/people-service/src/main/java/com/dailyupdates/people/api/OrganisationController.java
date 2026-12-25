package com.dailyupdates.people.api;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.List;

import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.people.application.OrganisationService;
import com.dailyupdates.people.domain.Organisation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/organisation")
class OrganisationController {

    record ChangeOrganisation(@Pattern(regexp = ".*\\S.*", message = "must not be blank") @Size(max = 100) String name,
                              String timeZone, List<DayOfWeek> workingDays, LocalTime workStartsAt,
                              LocalTime workEndsAt, LocalTime reminderAt) {
    }

    record View(String id, String name, String timeZone, List<DayOfWeek> workingDays, LocalTime workStartsAt,
                LocalTime workEndsAt, LocalTime reminderAt, long version) {

        static View of(Organisation organisation) {
            return new View(organisation.id(), organisation.name(), organisation.timeZone(), organisation.workingDays(),
                    organisation.workStartsAt(), organisation.workEndsAt(), organisation.reminderAt(), organisation.version());
        }
    }

    private final OrganisationService organisations;

    OrganisationController(OrganisationService organisations) {
        this.organisations = organisations;
    }

    @GetMapping
    View get(@AuthenticationPrincipal CurrentPerson me) {
        return View.of(organisations.get(me));
    }

    @PatchMapping
    View change(@AuthenticationPrincipal CurrentPerson me,
                @RequestHeader(name = "If-Match", required = false) String ifMatch,
                @Valid @RequestBody ChangeOrganisation request) {
        return View.of(organisations.change(me, ifMatch, new OrganisationService.Change(request.name(), request.timeZone(),
                request.workingDays(), request.workStartsAt(), request.workEndsAt(), request.reminderAt())));
    }
}
