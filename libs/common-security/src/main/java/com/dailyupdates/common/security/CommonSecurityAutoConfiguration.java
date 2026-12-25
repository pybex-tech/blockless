package com.dailyupdates.common.security;

import java.util.Collection;
import java.util.List;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

/** Every request needs a valid token. App tokens cannot reach /internal, and internal ones cannot reach /v1. */
@AutoConfiguration(before = OAuth2ResourceServerAutoConfiguration.class)
@EnableConfigurationProperties(SecurityProperties.class)
public class CommonSecurityAutoConfiguration {

    private static final String PERSON = "PERSON";
    private static final String INTERNAL = "INTERNAL";

    @Bean
    @ConditionalOnMissingBean
    JwtDecoder jwtDecoder(SecurityProperties properties) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(properties.jwksUri())
                .jwsAlgorithm(SignatureAlgorithm.ES256).build();
        decoder.setJwtValidator(tokenRules(properties));
        return decoder;
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, SecurityProperties properties) throws Exception {
        String[] open = properties.publicPaths().toArray(String[]::new);
        return http
                .csrf(AbstractHttpConfigurer::disable) // no cookies, so nothing to forge
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers("/actuator/**", "/v3/api-docs/**", "/v3/api-docs.yaml", "/error").permitAll()
                        .requestMatchers(open).permitAll()
                        .requestMatchers("/internal/**").hasAuthority(INTERNAL)
                        .anyRequest().hasAuthority(PERSON))
                .oauth2ResourceServer(server -> server
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(CommonSecurityAutoConfiguration::authenticate))
                        .authenticationEntryPoint((request, response, error) -> {
                            response.setHeader("WWW-Authenticate", "Bearer");
                            SecurityProblems.write(response, HttpStatus.UNAUTHORIZED, "SIGN_IN_REQUIRED",
                                    "Sign in again");
                        })
                        .accessDeniedHandler((request, response, error) -> SecurityProblems.write(response,
                                HttpStatus.FORBIDDEN, "NOT_ALLOWED", "You are not allowed to do this")))
                .build();
    }

    public static OAuth2TokenValidator<Jwt> tokenRules(SecurityProperties properties) {
        OAuth2TokenValidator<Jwt> audience = jwt -> isFor(jwt, TokenClaims.APP_AUDIENCE) != isFor(jwt, TokenClaims.INTERNAL_AUDIENCE)
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "Wrong audience", null));
        return new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(properties.issuer()), audience);
    }

    private static boolean isFor(Jwt jwt, String audience) {
        return jwt.getAudience() != null && jwt.getAudience().contains(audience);
    }

    private static AbstractAuthenticationToken authenticate(Jwt jwt) {
        if (isFor(jwt, TokenClaims.INTERNAL_AUDIENCE)) {
            return new TokenAuthentication(jwt, jwt.getSubject(), List.of(new SimpleGrantedAuthority(INTERNAL)));
        }
        CurrentPerson person = new CurrentPerson(jwt.getSubject(),
                jwt.getClaimAsString(TokenClaims.ORGANISATION),
                Role.valueOf(jwt.getClaimAsString(TokenClaims.ROLE)),
                jwt.getClaimAsString(TokenClaims.SESSION));
        return new TokenAuthentication(jwt, person, List.of(new SimpleGrantedAuthority(PERSON)));
    }

    private static final class TokenAuthentication extends AbstractAuthenticationToken {
        private final Jwt jwt;
        private final Object principal;

        TokenAuthentication(Jwt jwt, Object principal, Collection<? extends GrantedAuthority> authorities) {
            super(authorities);
            this.jwt = jwt;
            this.principal = principal;
            setAuthenticated(true);
        }

        @Override
        public Object getCredentials() {
            return jwt;
        }

        @Override
        public Object getPrincipal() {
            return principal;
        }
    }
}
