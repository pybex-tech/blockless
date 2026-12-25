package com.dailyupdates.common.test;

import java.time.Instant;
import java.util.Date;

import com.dailyupdates.common.security.CommonSecurityAutoConfiguration;
import com.dailyupdates.common.security.Role;
import com.dailyupdates.common.security.SecurityProperties;
import com.dailyupdates.common.security.TokenClaims;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/** Issues real signed tokens, so tests go through the same checks as production. */
@TestConfiguration
public class TestTokens {

    private static final ECKey KEY = newKey();

    @Bean
    JwtDecoder testJwtDecoder(SecurityProperties properties) {
        var processor = new DefaultJWTProcessor<SecurityContext>();
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.ES256, new ImmutableJWKSet<>(new JWKSet(KEY))));
        processor.setJWTClaimsSetVerifier((claims, context) -> { });
        var decoder = new NimbusJwtDecoder(processor);
        decoder.setJwtValidator(CommonSecurityAutoConfiguration.tokenRules(properties));
        return decoder;
    }

    public static String person(String id, String organisationId, Role role) {
        return "Bearer " + sign(claims(TokenClaims.APP_AUDIENCE).subject(id)
                .claim(TokenClaims.ORGANISATION, organisationId)
                .claim(TokenClaims.ROLE, role.name())
                .claim(TokenClaims.SESSION, "session-" + id));
    }

    /** @param name the calling service, such as {@code identity-service} */
    public static String service(String name) {
        return "Bearer " + sign(claims(TokenClaims.INTERNAL_AUDIENCE).subject(name));
    }

    public static String expired(String id, String organisationId, Role role) {
        return "Bearer " + sign(claims(TokenClaims.APP_AUDIENCE).subject(id)
                .claim(TokenClaims.ORGANISATION, organisationId).claim(TokenClaims.ROLE, role.name())
                .expirationTime(Date.from(Instant.now().minusSeconds(3600))));
    }

    private static JWTClaimsSet.Builder claims(String audience) {
        return new JWTClaimsSet.Builder().issuer("https://identity.daily-updates").audience(audience)
                .issueTime(Date.from(Instant.now().minusSeconds(7200)))
                .expirationTime(Date.from(Instant.now().plusSeconds(600)));
    }

    private static String sign(JWTClaimsSet.Builder claims) {
        try {
            var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(KEY.getKeyID()).build(), claims.build());
            jwt.sign(new ECDSASigner(KEY));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ECKey newKey() {
        try {
            return new ECKeyGenerator(Curve.P_256).keyID("test").generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }
}
