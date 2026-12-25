package com.dailyupdates.calendar.api;

import com.dailyupdates.calendar.application.TeamsAlerts;
import com.dailyupdates.common.security.InternalCallers;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** For other services only. The gateway has no route here, and app tokens are refused. */
@Hidden
@RestController
@RequestMapping("/internal/teams-alerts")
class InternalTeamsController {

    /** @param body may be null */
    record Alert(@NotBlank String personId, @NotBlank String title, String body) {
    }

    private final TeamsAlerts alerts;

    InternalTeamsController(TeamsAlerts alerts) {
        this.alerts = alerts;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void send(@AuthenticationPrincipal String caller, @Valid @RequestBody Alert alert) {
        InternalCallers.allowOnly(caller, InternalCallers.NOTIFICATION);
        alerts.send(alert.personId(), alert.title(), alert.body());
    }
}
