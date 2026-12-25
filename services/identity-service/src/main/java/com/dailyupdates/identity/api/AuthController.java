package com.dailyupdates.identity.api;

import java.time.Instant;
import java.util.List;

import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.common.security.Role;
import com.dailyupdates.common.web.ApiException;
import com.dailyupdates.identity.application.Sessions;
import com.dailyupdates.identity.application.SignIn;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/auth")
class AuthController {

    record CodeRequest(@NotBlank @Pattern(regexp = "\\+[1-9]\\d{7,14}", message = "must look like +915550104821") String phone) {
    }

    record TokenRequest(@NotBlank @Size(max = 50) String challengeId,
                        @NotBlank @Pattern(regexp = "\\d{6}", message = "must be 6 digits") String code,
                        @Size(max = 100) String deviceName) {
    }

    record RefreshRequest(@NotBlank @Size(max = 200) String refreshToken) {
    }

    record PersonView(String id, String name, Role role) {
    }

    record SignedInView(@JsonUnwrapped Sessions.Tokens tokens, PersonView person) {
    }

    record SessionView(String id, String deviceName, Instant createdAt, Instant lastUsedAt, boolean current) {
    }

    record SessionList(List<SessionView> items) {
    }

    private final SignIn signIn;
    private final Sessions sessions;

    AuthController(SignIn signIn, Sessions sessions) {
        this.signIn = signIn;
        this.sessions = sessions;
    }

    @PostMapping("/otp")
    @SecurityRequirements // none
    @ResponseStatus(HttpStatus.ACCEPTED)
    SignIn.Challenge requestCode(@Valid @RequestBody CodeRequest request) {
        return signIn.requestCode(request.phone());
    }

    @PostMapping("/token")
    @SecurityRequirements
    SignedInView exchange(@Valid @RequestBody TokenRequest request) {
        SignIn.SignedIn result = signIn.exchange(request.challengeId(), request.code(), request.deviceName());
        return new SignedInView(result.tokens(),
                new PersonView(result.person().id(), result.person().name(), result.person().role()));
    }

    @PostMapping("/refresh")
    @SecurityRequirements
    Sessions.Tokens refresh(@Valid @RequestBody RefreshRequest request) {
        return signIn.refresh(request.refreshToken());
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(@AuthenticationPrincipal CurrentPerson me) {
        sessions.end(me.id(), me.sessionId());
    }

    @GetMapping("/sessions")
    SessionList sessions(@AuthenticationPrincipal CurrentPerson me) {
        return new SessionList(sessions.of(me.id()).stream()
                .map(session -> new SessionView(session.id(), session.deviceName(), session.createdAt(),
                        session.lastUsedAt(), session.id().equals(me.sessionId())))
                .toList());
    }

    @DeleteMapping("/sessions/{sessionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void endSession(@AuthenticationPrincipal CurrentPerson me, @PathVariable String sessionId) {
        if (!sessions.end(me.id(), sessionId)) {
            throw ApiException.notFound("Session");
        }
    }
}
