package com.dailyupdates.common.web;

import org.springframework.http.HttpStatus;

/** An error the caller can act on. The code is stable; the title is for people. */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public ApiException(HttpStatus status, String code, String title) {
        super(title);
        this.status = status;
        this.code = code;
    }

    public static ApiException invalid(String code, String title) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, title);
    }

    public static ApiException notAllowed(String code, String title) {
        return new ApiException(HttpStatus.FORBIDDEN, code, title);
    }

    /** Also used for things that exist but are hidden from this person. */
    public static ApiException notFound(String what) {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", what + " not found");
    }

    public static ApiException conflict(String code, String title) {
        return new ApiException(HttpStatus.CONFLICT, code, title);
    }

    public static ApiException staleVersion() {
        return new ApiException(HttpStatus.PRECONDITION_FAILED, "STALE_VERSION",
                "Someone else changed this first. Reload and try again");
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }
}
