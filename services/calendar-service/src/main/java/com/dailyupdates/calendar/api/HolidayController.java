package com.dailyupdates.calendar.api;

import java.time.LocalDate;
import java.util.List;

import com.dailyupdates.calendar.application.Holidays;
import com.dailyupdates.calendar.domain.HolidayList.Holiday;
import com.dailyupdates.common.security.CurrentPerson;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/holidays")
class HolidayController {

    record SetHoliday(@NotBlank @Size(max = 100) String name) {
    }

    record HolidayPage(List<Holiday> items) {
    }

    private final Holidays holidays;

    HolidayController(Holidays holidays) {
        this.holidays = holidays;
    }

    @GetMapping
    HolidayPage list(@AuthenticationPrincipal CurrentPerson me, @RequestParam(required = false) Integer year) {
        return new HolidayPage(holidays.list(me, year));
    }

    @PutMapping("/{date}")
    Holiday set(@AuthenticationPrincipal CurrentPerson me, @PathVariable LocalDate date, @Valid @RequestBody SetHoliday request) {
        return holidays.set(me, date, request.name());
    }

    @DeleteMapping("/{date}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@AuthenticationPrincipal CurrentPerson me, @PathVariable LocalDate date) {
        holidays.remove(me, date);
    }
}
