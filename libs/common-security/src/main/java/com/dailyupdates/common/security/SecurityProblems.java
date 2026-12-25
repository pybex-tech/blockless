package com.dailyupdates.common.security;

import java.io.IOException;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;

/** Errors raised before a request reaches a controller, in the same shape as all the others. */
final class SecurityProblems {

    private SecurityProblems() {
    }

    static void write(HttpServletResponse response, HttpStatus status, String code, String title) throws IOException {
        response.setStatus(status.value());
        response.setContentType("application/problem+json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("""
                {"type":"https://api.example.com/problems/%s","title":"%s","status":%d,"code":"%s"}"""
                .formatted(code.toLowerCase().replace('_', '-'), title, status.value(), code));
    }
}
