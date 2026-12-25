package com.dailyupdates.location.api;

import java.time.Instant;
import java.util.List;

import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.location.application.SharingService;
import com.dailyupdates.location.application.TeamLocations;
import com.dailyupdates.location.domain.Sharing.Choice;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/location")
class LocationController {

    /** @param textVersion which consent text the app showed */
    record Consent(@NotNull Choice choice, @NotBlank @Size(max = 50) String textVersion) {
    }

    record Switch(@NotNull Boolean on) {
    }

    record Ping(@NotNull @DecimalMin("-90") @DecimalMax("90") Double lat, @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng,
                @DecimalMin("0") Double accuracyMetres, @NotNull Instant recordedAt) {
        @Override
        public String toString() {
            return "Ping[hidden]";
        }
    }

    record Pings(@NotNull @Size(min = 1, max = 300) List<@NotNull @Valid Ping> pings) {
    }

    private final SharingService sharing;
    private final TeamLocations team;

    LocationController(SharingService sharing, TeamLocations team) {
        this.sharing = sharing;
        this.team = team;
    }

    @GetMapping("/me")
    SharingService.MyLocation me(@AuthenticationPrincipal CurrentPerson me) {
        return sharing.get(me);
    }

    @PostMapping("/consent")
    SharingService.MyLocation choose(@AuthenticationPrincipal CurrentPerson me, @Valid @RequestBody Consent request) {
        return sharing.choose(me, request.choice(), request.textVersion());
    }

    @PutMapping("/sharing")
    SharingService.MyLocation turn(@AuthenticationPrincipal CurrentPerson me, @Valid @RequestBody Switch request) {
        return sharing.turn(me, request.on());
    }

    @PostMapping("/pings")
    @ResponseStatus(HttpStatus.ACCEPTED)
    SharingService.Received receive(@AuthenticationPrincipal CurrentPerson me, @Valid @RequestBody Pings request) {
        return sharing.receive(me, request.pings().stream()
                .map(ping -> new SharingService.Ping(ping.lat(), ping.lng(), ping.accuracyMetres(), ping.recordedAt())).toList());
    }

    @DeleteMapping("/me/history")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteHistory(@AuthenticationPrincipal CurrentPerson me) {
        sharing.deleteHistory(me.id());
    }

    @GetMapping("/team")
    TeamLocations.Team team(@AuthenticationPrincipal CurrentPerson me, @RequestParam(required = false) String projectId) {
        return team.team(me, projectId);
    }

    @GetMapping("/people/{personId}")
    TeamLocations.PersonLocation person(@AuthenticationPrincipal CurrentPerson me, @PathVariable String personId) {
        return team.person(me, personId);
    }
}
