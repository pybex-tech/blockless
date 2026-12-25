package com.dailyupdates.gateway;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.server.SecurityWebFilterChain;
import reactor.core.publisher.Mono;

@Configuration
@EnableWebFluxSecurity
class GatewaySecurity {

    @Bean
    SecurityWebFilterChain security(ServerHttpSecurity http, RevokedSessions revoked, @Value("${app.show-api-docs}") boolean showApiDocs) {
        String[] apiDocs = {"/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/swagger-config", "/docs/**"};
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .authorizeExchange(requests -> requests
                        .pathMatchers("/v1/auth/otp", "/v1/auth/token", "/v1/auth/refresh").permitAll()
                        .pathMatchers("/v1/integrations/microsoft/callback").permitAll()
                        .pathMatchers("/actuator/health/**").permitAll()
                        .pathMatchers("/actuator/prometheus").permitAll() // keep this path off the public load balancer
                        .pathMatchers("/v1/**").authenticated()
                        .pathMatchers(apiDocs).access((person, request) -> Mono.just(new AuthorizationDecision(showApiDocs)))
                        .anyExchange().denyAll())
                .oauth2ResourceServer(server -> server
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(rejectRevoked(revoked)))
                        .authenticationEntryPoint((exchange, error) ->
                                Problems.write(exchange.getResponse(), HttpStatus.UNAUTHORIZED, "SIGN_IN_REQUIRED", "Sign in again")))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((exchange, error) ->
                                Problems.write(exchange.getResponse(), HttpStatus.UNAUTHORIZED, "SIGN_IN_REQUIRED", "Sign in again"))
                        .accessDeniedHandler((exchange, error) ->
                                Problems.write(exchange.getResponse(), HttpStatus.NOT_FOUND, "NOT_FOUND", "Not found")))
                .build();
    }

    @Bean
    ReactiveJwtDecoder jwtDecoder(@Value("${app.security.jwks-uri}") String keys, @Value("${app.security.issuer}") String issuer) {
        var decoder = NimbusReactiveJwtDecoder.withJwkSetUri(keys).jwsAlgorithm(SignatureAlgorithm.ES256).build();
        OAuth2TokenValidator<Jwt> forTheApp = jwt -> jwt.getAudience() != null && jwt.getAudience().contains("daily-updates")
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "Wrong audience", null));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(issuer), forTheApp));
        return decoder;
    }

    private static Converter<Jwt, Mono<AbstractAuthenticationToken>> rejectRevoked(RevokedSessions revoked) {
        return jwt -> revoked.contains(jwt.getClaimAsString("sid"))
                .flatMap(isRevoked -> isRevoked
                        ? Mono.error(new InvalidBearerTokenException("This session has ended"))
                        : Mono.just(new JwtAuthenticationToken(jwt, List.of())));
    }
}
