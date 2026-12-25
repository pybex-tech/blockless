package com.dailyupdates.notification.api;

import java.util.List;

import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.notification.application.Devices;
import com.dailyupdates.notification.application.Inbox;
import com.dailyupdates.notification.application.Reminders;
import com.dailyupdates.notification.domain.Device.Platform;
import com.dailyupdates.notification.domain.Preferences;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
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
@RequestMapping("/v1/notifications")
class NotificationController {

    /**
     * Which push messages to get. The inbox always shows everything.
     *
     * @param teams also send them to Microsoft Teams. Stays as it is if left out
     */
    record PushPreferences(@NotNull Boolean tasks, @NotNull Boolean updates, @NotNull Boolean comments, @NotNull Boolean reminders,
                           Boolean teams) {
        static PushPreferences of(Preferences saved) {
            return new PushPreferences(saved.tasks(), saved.updates(), saved.comments(), saved.reminders(), saved.wantsTeams());
        }
    }

    /** @param token what Firebase gave the app on this phone */
    record RegisterDevice(@NotBlank @Size(max = 4096) String token, @NotNull Platform platform) {
    }

    record Remind(@NotEmpty @Size(max = 200) List<@NotBlank String> personIds) {
    }

    private final Inbox inbox;
    private final Devices devices;
    private final Reminders reminders;

    NotificationController(Inbox inbox, Devices devices, Reminders reminders) {
        this.inbox = inbox;
        this.devices = devices;
        this.reminders = reminders;
    }

    @GetMapping
    Inbox.InboxPage list(@AuthenticationPrincipal CurrentPerson me, @RequestParam(required = false) String cursor,
                         @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        return inbox.list(me, cursor, limit);
    }

    @PostMapping("/{notificationId}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void markRead(@AuthenticationPrincipal CurrentPerson me, @PathVariable String notificationId) {
        inbox.markRead(me, notificationId);
    }

    @PostMapping("/read-all")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void markAllRead(@AuthenticationPrincipal CurrentPerson me) {
        inbox.markAllRead(me);
    }

    @GetMapping("/preferences")
    PushPreferences preferences(@AuthenticationPrincipal CurrentPerson me) {
        return PushPreferences.of(devices.preferences(me));
    }

    @PutMapping("/preferences")
    PushPreferences change(@AuthenticationPrincipal CurrentPerson me, @Valid @RequestBody PushPreferences wanted) {
        boolean teams = wanted.teams() == null ? devices.preferences(me).wantsTeams() : wanted.teams();
        var changed = new Preferences(me.id(), wanted.tasks(), wanted.updates(), wanted.comments(), wanted.reminders(), teams);
        devices.change(changed);
        return PushPreferences.of(changed);
    }

    @PutMapping("/devices/{deviceId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void register(@AuthenticationPrincipal CurrentPerson me, @PathVariable @Size(max = 200) String deviceId,
                  @Valid @RequestBody RegisterDevice request) {
        devices.register(me, deviceId, request.token(), request.platform());
    }

    @DeleteMapping("/devices/{deviceId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void unregister(@AuthenticationPrincipal CurrentPerson me, @PathVariable String deviceId) {
        devices.remove(me, deviceId);
    }

    @PostMapping("/reminders")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Reminders.Result remind(@AuthenticationPrincipal CurrentPerson me, @Valid @RequestBody Remind request) {
        return reminders.remind(me, request.personIds());
    }
}
