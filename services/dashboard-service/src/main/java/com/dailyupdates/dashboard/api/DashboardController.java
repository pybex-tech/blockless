package com.dailyupdates.dashboard.api;

import java.time.LocalDate;

import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.dashboard.application.DashboardService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/dashboard")
class DashboardController {

    private final DashboardService dashboard;

    DashboardController(DashboardService dashboard) {
        this.dashboard = dashboard;
    }

    @GetMapping("/team-today")
    DashboardService.TeamToday teamToday(@AuthenticationPrincipal CurrentPerson me, @RequestParam(required = false) String projectId) {
        return dashboard.teamToday(me, projectId);
    }

    @GetMapping("/people/{personId}")
    DashboardService.PersonDay personDay(@AuthenticationPrincipal CurrentPerson me, @PathVariable String personId,
                                         @RequestParam(required = false) LocalDate date) {
        return dashboard.personDay(me, personId, date);
    }
}
