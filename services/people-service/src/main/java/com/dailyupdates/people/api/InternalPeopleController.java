package com.dailyupdates.people.api;

import java.util.List;

import com.dailyupdates.common.security.InternalCallers;
import com.dailyupdates.common.security.Role;
import com.dailyupdates.common.web.ApiException;
import com.dailyupdates.people.application.PeopleService;
import com.dailyupdates.people.domain.Person;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** For other services only. The gateway has no route here, and app tokens are refused. */
@Hidden
@RestController
@RequestMapping("/internal/people")
class InternalPeopleController {

    record Lookup(@NotBlank String phone) {
    }

    record PersonView(String id, String organisationId, String name, Role role) {

        static PersonView of(Person person) {
            return new PersonView(person.id(), person.organisationId(), person.name(), person.role());
        }
    }

    record Contact(String phone) {
    }

    private final PeopleService people;

    InternalPeopleController(PeopleService people) {
        this.people = people;
    }

    @PostMapping("/lookup")
    PersonView lookup(@AuthenticationPrincipal String caller, @Valid @RequestBody Lookup request) {
        InternalCallers.allowOnly(caller, InternalCallers.IDENTITY);
        return people.findForSignIn(request.phone()).map(PersonView::of).orElseThrow(() -> ApiException.notFound("Person"));
    }

    @PostMapping("/{personId}/activate")
    PersonView activate(@AuthenticationPrincipal String caller, @PathVariable String personId) {
        InternalCallers.allowOnly(caller, InternalCallers.IDENTITY);
        return people.activate(personId).map(PersonView::of).orElseThrow(() -> ApiException.notFound("Person"));
    }

    @GetMapping("/{personId}/contact")
    Contact contact(@AuthenticationPrincipal String caller, @PathVariable String personId) {
        InternalCallers.allowOnly(caller, InternalCallers.NOTIFICATION);
        return people.phoneOf(personId).map(Contact::new).orElseThrow(() -> ApiException.notFound("Person"));
    }

    /** Only people who have one. */
    @GetMapping("/work-emails")
    List<PeopleService.WorkEmail> workEmails(@AuthenticationPrincipal String caller, @RequestParam String organisationId) {
        InternalCallers.allowOnly(caller, InternalCallers.CALENDAR);
        return people.workEmails(organisationId);
    }
}
