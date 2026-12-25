package com.dailyupdates.common.clients;

import java.time.Duration;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

import com.dailyupdates.common.web.ApiException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** Another service's /internal endpoints. Every call is retried once, so use it only for calls that are safe to repeat. */
public class InternalService {

    private static final Logger log = LoggerFactory.getLogger(InternalService.class);

    private final String name;
    private final RestClient http;
    private final CircuitBreaker circuit;
    private final Retry retry;

    public InternalService(String name, String url, RestClient.Builder builder, ServiceTokens tokens) {
        this.name = name;
        this.http = builder.baseUrl(url).requestFactory(Timeouts.internal())
                .requestInitializer(request -> request.getHeaders().setBearerAuth(tokens.current())).build();
        // A 4xx is an answer, not a sign that the service is in trouble
        this.circuit = CircuitBreaker.of(name, CircuitBreakerConfig.custom()
                .ignoreExceptions(HttpClientErrorException.class).build());
        this.retry = Retry.of(name, RetryConfig.custom().maxAttempts(2).waitDuration(Duration.ofMillis(100))
                .ignoreExceptions(CallNotPermittedException.class, HttpClientErrorException.class).build());
    }

    /**
     * Empty if the service answers 404. Other 4xx answers are thrown as they are.
     *
     * @throws ApiException 503 with this title if the service doesn't answer
     */
    public <T> Optional<T> call(String titleIfDown, Function<RestClient, T> request) {
        Supplier<T> call = Retry.decorateSupplier(retry, CircuitBreaker.decorateSupplier(circuit, () -> request.apply(http)));
        try {
            return Optional.ofNullable(call.get());
        } catch (HttpClientErrorException.NotFound e) {
            return Optional.empty();
        } catch (HttpClientErrorException e) {
            throw e;
        } catch (RestClientException | CallNotPermittedException e) {
            log.warn("{} is not answering: {}", name, e.getMessage());
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "TRY_AGAIN_LATER", titleIfDown);
        }
    }
}
