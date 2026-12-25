package com.dailyupdates.common.web;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** Turns every error into application/problem+json with a stable code. */
@RestControllerAdvice
public class ProblemHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ProblemHandler.class);

    @ExceptionHandler
    ResponseEntity<Object> onApiError(ApiException e) {
        return respond(problem(e.status(), e.code(), e.getMessage()));
    }

    @ExceptionHandler
    ResponseEntity<Object> onStaleVersion(OptimisticLockingFailureException e) {
        return onApiError(ApiException.staleVersion());
    }

    @ExceptionHandler
    ResponseEntity<Object> onInvalidParameter(ConstraintViolationException e) {
        return respond(problem(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Some fields are not valid"));
    }

    /** Left to Spring Security, which writes the 401 or 403. */
    @ExceptionHandler({AccessDeniedException.class, AuthenticationException.class})
    void onSecurityError(RuntimeException e) {
        throw e;
    }

    @ExceptionHandler
    ResponseEntity<Object> onUnexpected(Exception e) {
        log.error("Unexpected error", e);
        return respond(problem(HttpStatus.INTERNAL_SERVER_ERROR, "UNEXPECTED", "Something went wrong"));
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException e,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        ProblemDetail problem = problem(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Some fields are not valid");
        List<Map<String, String>> fields = e.getBindingResult().getFieldErrors().stream()
                .map(field -> Map.of("field", field.getField(), "message", String.valueOf(field.getDefaultMessage())))
                .toList();
        problem.setProperty("errors", fields);
        return respond(problem);
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception e, Object body, HttpHeaders headers,
            HttpStatusCode statusCode, WebRequest request) {
        HttpStatus status = HttpStatus.valueOf(statusCode.value());
        String code = status == HttpStatus.BAD_REQUEST ? "INVALID_INPUT" : status.name();
        String title = status == HttpStatus.BAD_REQUEST ? "The request is not valid" : status.getReasonPhrase();
        ResponseEntity<Object> response = respond(problem(status, code, title));
        return ResponseEntity.status(status).headers(headers).headers(response.getHeaders()).body(response.getBody());
    }

    private static ProblemDetail problem(HttpStatus status, String code, String title) {
        ProblemDetail problem = ProblemDetail.forStatus(status);
        problem.setType(URI.create("https://api.example.com/problems/" + code.toLowerCase(Locale.ROOT).replace('_', '-')));
        problem.setTitle(title);
        problem.setProperty("code", code);
        String traceId = MDC.get("traceId");
        if (traceId != null) {
            problem.setProperty("traceId", traceId);
        }
        return problem;
    }

    private static ResponseEntity<Object> respond(ProblemDetail problem) {
        return ResponseEntity.status(problem.getStatus())
                .header(HttpHeaders.CONTENT_TYPE, "application/problem+json")
                .body(problem);
    }
}
