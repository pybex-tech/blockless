package com.dailyupdates.identity.infrastructure;

import java.time.Duration;
import java.util.List;

import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.mongo.CollectionSetup;
import com.dailyupdates.common.security.CommonSecurityAutoConfiguration;
import com.dailyupdates.common.security.SecurityProperties;
import com.dailyupdates.common.security.TextCipher;
import com.dailyupdates.identity.application.IdentityProperties;
import com.dailyupdates.identity.application.SigningKeys;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaAdmin.NewTopics;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import static com.dailyupdates.common.mongo.CollectionSetup.ascending;
import static com.dailyupdates.common.mongo.CollectionSetup.expireAfter;

@Configuration
class IdentityConfiguration {

    @Bean
    TextCipher textCipher(IdentityProperties properties) {
        return new TextCipher(properties.encryptionKey(), properties.hashKey());
    }

    /** This service has the signing keys itself, so it needn't fetch them over HTTP like the others. */
    @Bean
    JwtDecoder jwtDecoder(SigningKeys keys, SecurityProperties security) {
        JWKSource<SecurityContext> source = (selector, context) -> selector.select(keys.publicKeys());
        var processor = new DefaultJWTProcessor<SecurityContext>();
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.ES256, source));
        processor.setJWTClaimsSetVerifier((claims, context) -> { }); // the validator below checks the claims
        var decoder = new NimbusJwtDecoder(processor);
        decoder.setJwtValidator(CommonSecurityAutoConfiguration.tokenRules(security));
        return decoder;
    }

    @Bean
    InitializingBean identityCollections(CollectionSetup setup) {
        return () -> setup
                .collection("sessions", List.of("personId", "organisationId", "role", "expiresAt"),
                        ascending("personId"), expireAfter("expiresAt", Duration.ZERO))
                .collection("refreshTokens", List.of("sessionId", "expiresAt"),
                        ascending("sessionId"), expireAfter("expiresAt", Duration.ZERO))
                .collection("signingKeys", List.of("encryptedKey", "createdAt", "expiresAt"),
                        expireAfter("expiresAt", Duration.ZERO));
    }

    @Bean
    NewTopics topics(@Value("${app.kafka.replicas}") int replicas) {
        return new NewTopics(
                Topics.keptFor(Topics.SESSION, Duration.ofDays(30), replicas),
                Topics.deadLetters("identity-service", Topics.PERSON, replicas));
    }
}
