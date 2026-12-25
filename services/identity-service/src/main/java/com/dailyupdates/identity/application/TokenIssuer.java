package com.dailyupdates.identity.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;

import com.dailyupdates.common.security.SecurityProperties;
import com.dailyupdates.common.security.TokenClaims;
import com.dailyupdates.identity.domain.Session;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.springframework.stereotype.Component;

@Component
public class TokenIssuer {

    private final SigningKeys keys;
    private final SecurityProperties security;
    private final IdentityProperties properties;
    private final Clock clock;

    TokenIssuer(SigningKeys keys, SecurityProperties security, IdentityProperties properties, Clock clock) {
        this.keys = keys;
        this.security = security;
        this.properties = properties;
        this.clock = clock;
    }

    String accessToken(Session session) {
        return sign(claims(TokenClaims.APP_AUDIENCE, properties.accessTokenLifetime())
                .subject(session.personId())
                .claim(TokenClaims.ORGANISATION, session.organisationId())
                .claim(TokenClaims.ROLE, session.role().name())
                .claim(TokenClaims.SESSION, session.id()));
    }

    /** Lets a service call another one's /internal endpoints. */
    public String serviceToken(String service) {
        return sign(claims(TokenClaims.INTERNAL_AUDIENCE, properties.serviceTokenLifetime()).subject(service));
    }

    private JWTClaimsSet.Builder claims(String audience, Duration lifetime) {
        Instant now = clock.instant();
        return new JWTClaimsSet.Builder().issuer(security.issuer()).audience(audience)
                .issueTime(Date.from(now)).expirationTime(Date.from(now.plus(lifetime)));
    }

    private String sign(JWTClaimsSet.Builder claims) {
        try {
            ECKey key = keys.current();
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(key.getKeyID()).build(), claims.build());
            jwt.sign(new ECDSASigner(key));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException("Could not sign a token", e);
        }
    }
}
