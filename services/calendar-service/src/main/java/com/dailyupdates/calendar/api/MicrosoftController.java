package com.dailyupdates.calendar.api;

import com.dailyupdates.calendar.application.MicrosoftConnections;
import com.dailyupdates.common.security.CurrentPerson;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/integrations/microsoft")
class MicrosoftController {

    /** Both come from the link that opened the app again. */
    record Finish(@NotBlank @Size(max = 200) String state, @NotBlank @Size(max = 10_000) String code) {
        @Override
        public String toString() {
            return "Finish[hidden]";
        }
    }

    private final MicrosoftConnections connections;

    MicrosoftController(MicrosoftConnections connections) {
        this.connections = connections;
    }

    @GetMapping
    MicrosoftConnections.Status status(@AuthenticationPrincipal CurrentPerson me) {
        return connections.status(me);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    MicrosoftConnections.Started start(@AuthenticationPrincipal CurrentPerson me) {
        return connections.start(me);
    }

    /** Where Microsoft sends the browser. Needs no token, because the browser has none. The app never calls this itself. */
    @GetMapping("/callback")
    @SecurityRequirements // none
    @ApiResponse(responseCode = "302", description = "On to Microsoft's sign-in page, or back to the app")
    ResponseEntity<Void> comeBack(@RequestParam(required = false) String state, @RequestParam(required = false) String code,
                                  @RequestParam(required = false) String tenant, @RequestParam(required = false) String error) {
        return ResponseEntity.status(HttpStatus.FOUND).location(connections.comeBack(state, code, tenant, error))
                .header("Cache-Control", "no-store").header("Referrer-Policy", "no-referrer").build();
    }

    @PostMapping("/finish")
    MicrosoftConnections.Status finish(@AuthenticationPrincipal CurrentPerson me, @Valid @RequestBody Finish request) {
        return connections.finish(me, request.state(), request.code());
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void disconnect(@AuthenticationPrincipal CurrentPerson me) {
        connections.disconnect(me);
    }
}
