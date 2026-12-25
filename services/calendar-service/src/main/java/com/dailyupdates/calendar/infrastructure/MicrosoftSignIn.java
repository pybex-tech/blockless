package com.dailyupdates.calendar.infrastructure;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.dailyupdates.calendar.application.Microsoft.MicrosoftException;
import com.dailyupdates.calendar.application.Microsoft.MicrosoftException.Kind;
import com.dailyupdates.calendar.application.MicrosoftProperties;
import com.dailyupdates.common.clients.Timeouts;
import io.micrometer.observation.ObservationRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.http.MediaType;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;

/** Microsoft's sign-in pages and tokens. */
@Component
class MicrosoftSignIn {

    private static final Logger log = LoggerFactory.getLogger(MicrosoftSignIn.class);
    private static final String GRAPH = "https://graph.microsoft.com/.default";
    /** Global Administrator and Privileged Role Administrator, the roles that may approve an app like ours. */
    private static final List<String> ADMIN_ROLES = List.of(
            "62e90394-69f5-4237-9190-012177145e10", "e8611ab8-c189-46e8-94e1-60213ab1f814");
    /** Our app is unknown to that company, disabled, or not approved, or the company itself is gone. */
    private static final List<Integer> ACCESS_REMOVED = List.of(700016, 7000112, 7000229, 65001, 500011, 90002);
    private static final List<Integer> OUR_SECRET_IS_WRONG = List.of(7000215, 7000222);

    private record Tokens(String accessToken, String idToken, long expiresIn) {
    }

    private record Kept(String token, Instant renewAt) {
    }

    private final MicrosoftProperties properties;
    private final RestClient http;
    private final Clock clock;
    private final Map<String, Kept> kept = new ConcurrentHashMap<>();

    MicrosoftSignIn(MicrosoftProperties properties, RestClient.Builder builder, Clock clock) {
        this.properties = properties;
        this.http = builder.baseUrl(properties.loginUrl()).requestFactory(Timeouts.outside()).observationRegistry(ObservationRegistry.NOOP).build();
        this.clock = clock;
    }

    URI approvalPage(String state) {
        return page("/{tenant}/v2.0/adminconsent", Map.of("tenant", properties.tenant(), "scope", GRAPH, "state", state));
    }

    URI signInPage(String tenant, String state, String nonce, String codeChallenge) {
        return page("/{tenant}/oauth2/v2.0/authorize", Map.of("tenant", tenant, "scope", "openid profile", "state", state,
                "response_type", "code", "response_mode", "query", "nonce", nonce, "code_challenge", codeChallenge, "code_challenge_method", "S256"));
    }

    private URI page(String path, Map<String, String> values) {
        var page = UriComponentsBuilder.fromUriString(properties.loginUrl()).path(path)
                .queryParam("client_id", "{client_id}").queryParam("redirect_uri", "{redirect_uri}");
        values.keySet().stream().filter(name -> !name.equals("tenant")).sorted().forEach(name -> page.queryParam(name, "{" + name + "}"));
        Map<String, Object> all = new HashMap<>(values);
        all.put("client_id", properties.clientId());
        all.put("redirect_uri", properties.redirectUri());
        return page.encode().buildAndExpand(all).toUri();
    }

    Optional<String> companyOf(String tenant, String code, String codeVerifier, String nonce) {
        var form = form("authorization_code", "openid profile");
        form.add("code", code);
        form.add("code_verifier", codeVerifier);
        form.add("redirect_uri", properties.redirectUri());
        Jwt token = verified(tenant, ask(tenant, form).idToken(), nonce);
        // Missing if the app registration lacks "groupMembershipClaims", and then nobody can connect. See README.md
        List<String> roles = token.getClaimAsStringList("wids");
        if (roles == null) {
            log.warn("Microsoft's sign-in token doesn't say which roles someone has. Is groupMembershipClaims set?");
        }
        return roles != null && ADMIN_ROLES.stream().anyMatch(roles::contains) ? Optional.of(token.getClaimAsString("tid")) : Optional.empty();
    }

    private Jwt verified(String tenant, String idToken, String nonce) {
        OAuth2TokenValidator<Jwt> meantForUs = token -> {
            String company = token.getClaimAsString("tid");
            boolean right = company != null && (properties.loginUrl() + "/" + company + "/v2.0").equals(token.getClaimAsString("iss"))
                    && token.getAudience() != null && token.getAudience().equals(List.of(properties.clientId()))
                    && nonce.equals(token.getClaimAsString("nonce"));
            return right ? OAuth2TokenValidatorResult.success()
                    : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "Not meant for this sign-in", null));
        };
        var decoder = NimbusJwtDecoder.withJwkSetUri(properties.loginUrl() + "/" + tenant + "/discovery/v2.0/keys").build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(new JwtTimestampValidator(), meantForUs));
        try {
            return decoder.decode(idToken);
        } catch (JwtValidationException e) {
            throw new MicrosoftException(Kind.REFUSED, "the sign-in token is not valid: " + e.getMessage());
        } catch (JwtException e) {
            throw new MicrosoftException(Kind.NOT_ANSWERING, "could not check the sign-in token: " + e.getMessage());
        }
    }

    /** For reading a company's data. Kept until shortly before it expires. */
    String accessToken(String tenantId) {
        Kept known = kept.get(tenantId);
        if (known == null || !clock.instant().isBefore(known.renewAt())) {
            Tokens tokens = ask(tenantId, form("client_credentials", GRAPH));
            known = new Kept(tokens.accessToken(), clock.instant().plusSeconds(tokens.expiresIn() / 2));
            kept.put(tenantId, known);
        }
        return known.token();
    }

    /** The company may have changed what we may do, which only shows in a new token. */
    void forget(String tenantId) {
        kept.remove(tenantId);
    }

    private MultiValueMap<String, String> form(String grantType, String scope) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("client_id", properties.clientId());
        form.add("client_secret", properties.clientSecret());
        form.add("grant_type", grantType);
        form.add("scope", scope);
        return form;
    }

    private Tokens ask(String tenant, MultiValueMap<String, String> form) {
        try {
            Map<?, ?> reply = http.post().uri("/{tenant}/oauth2/v2.0/token", tenant).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form).retrieve().body(Map.class);
            return new Tokens((String) reply.get("access_token"), (String) reply.get("id_token"), ((Number) reply.get("expires_in")).longValue());
        } catch (HttpClientErrorException e) {
            List<Integer> codes = codes(e);
            if (codes.stream().anyMatch(OUR_SECRET_IS_WRONG::contains)) {
                log.error("Microsoft refuses MICROSOFT_CLIENT_SECRET. It is wrong or has expired: {}", codes);
                throw new MicrosoftException(Kind.NOT_ANSWERING, "our own secret was refused");
            }
            if (codes.stream().anyMatch(ACCESS_REMOVED::contains)) {
                throw new MicrosoftException(Kind.ACCESS_REMOVED, "the company does not let us in: " + codes);
            }
            throw new MicrosoftException(e.getStatusCode().value() == 429 ? Kind.NOT_ANSWERING : Kind.REFUSED, "no token: " + codes);
        } catch (RestClientException e) {
            throw new MicrosoftException(Kind.NOT_ANSWERING, "no answer to a sign-in: " + e.getClass().getSimpleName());
        }
    }

    private static List<Integer> codes(HttpClientErrorException e) {
        try {
            Map<?, ?> problem = e.getResponseBodyAs(Map.class);
            return problem != null && problem.get("error_codes") instanceof List<?> codes
                    ? codes.stream().map(code -> ((Number) code).intValue()).toList() : List.of();
        } catch (RuntimeException unreadable) {
            return List.of();
        }
    }
}
