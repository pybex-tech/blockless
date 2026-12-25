package com.dailyupdates.gateway;

import java.io.IOException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.webflux.error.ErrorWebExceptionHandler;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/** Runs before Spring Boot's own error page. */
@Component
@Order(-2)
class GatewayErrors implements ErrorWebExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GatewayErrors.class);

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable error) {
        if (exchange.getResponse().isCommitted()) {
            return Mono.error(error);
        }
        HttpStatus status = error instanceof ResponseStatusException known ? HttpStatus.valueOf(known.getStatusCode().value())
                : error instanceof HttpStatusCodeException limit ? HttpStatus.valueOf(limit.getStatusCode().value()) // too many requests
                : error instanceof IOException ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.INTERNAL_SERVER_ERROR;
        return switch (status) {
            case NOT_FOUND -> Problems.write(exchange.getResponse(), status, "NOT_FOUND", "Not found");
            case TOO_MANY_REQUESTS -> Problems.write(exchange.getResponse(), status, "TOO_MANY_REQUESTS", "Slow down and try again");
            case SERVICE_UNAVAILABLE, GATEWAY_TIMEOUT -> {
                log.warn("{} is not answering: {}", exchange.getRequest().getPath(), error.toString());
                yield Problems.write(exchange.getResponse(), HttpStatus.SERVICE_UNAVAILABLE, "TRY_AGAIN_LATER", "Try again in a minute");
            }
            default -> {
                if (status.is5xxServerError()) {
                    log.error("Unexpected error on {}", exchange.getRequest().getPath(), error);
                }
                yield Problems.write(exchange.getResponse(), status, status.name(), status.getReasonPhrase());
            }
        };
    }
}
