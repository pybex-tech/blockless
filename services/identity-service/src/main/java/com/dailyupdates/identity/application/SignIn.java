package com.dailyupdates.identity.application;

import java.security.SecureRandom;
import java.util.Map;
import java.util.Optional;

import com.dailyupdates.common.clients.SmsSender;
import com.dailyupdates.common.mongo.Ids;
import com.dailyupdates.common.security.TextCipher;
import com.dailyupdates.common.web.ApiException;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class SignIn {

    public record Challenge(String challengeId, long expiresInSeconds, long resendAfterSeconds) {
    }

    public record SignedIn(Sessions.Tokens tokens, People.Person person) {
    }

    private static final Logger log = LoggerFactory.getLogger(SignIn.class);

    private final People people;
    private final CodeStore codes;
    private final SmsSender sms;
    private final Sessions sessions;
    private final TextCipher cipher;
    private final IdentityProperties properties;
    private final MeterRegistry metrics;
    private final SecureRandom random = new SecureRandom();

    SignIn(People people, CodeStore codes, SmsSender sms, Sessions sessions, TextCipher cipher,
           IdentityProperties properties, MeterRegistry metrics) {
        this.people = people;
        this.codes = codes;
        this.sms = sms;
        this.sessions = sessions;
        this.cipher = cipher;
        this.properties = properties;
        this.metrics = metrics;
    }

    public Challenge requestCode(String phone) {
        if (!codes.mayRequest(cipher.hash(phone))) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_CODES", "Wait before asking for another code");
        }
        Optional<People.Person> person = people.findByPhone(phone);
        String challengeId = Ids.next();
        String code = "%06d".formatted(random.nextInt(1_000_000));
        codes.save(challengeId, codeHash(challengeId, code), person.map(People.Person::id).orElse(""));
        // Sent in the background: waiting for it would make registered numbers answer more slowly than unknown ones.
        person.ifPresent(found -> Thread.startVirtualThread(() -> send(phone, code)));
        return new Challenge(challengeId, properties.codeLifetime().toSeconds(), properties.resendAfter().toSeconds());
    }

    public SignedIn exchange(String challengeId, String code, String deviceName) {
        People.Person person = codes.use(challengeId, codeHash(challengeId, code))
                .flatMap(people::activate)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "WRONG_CODE", "This code is wrong or has expired"));
        return new SignedIn(sessions.start(person, deviceName), person);
    }

    public Sessions.Tokens refresh(String refreshToken) {
        return sessions.refresh(refreshToken)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "SIGN_IN_REQUIRED", "Sign in again"));
    }

    private void send(String phone, String code) {
        try {
            sms.send(phone, properties.codeTemplateId(), Map.of("code", code));
            metrics.counter("signin.codes", "result", "sent").increment();
        } catch (RuntimeException e) {
            metrics.counter("signin.codes", "result", "failed").increment();
            log.error("Could not send a sign-in code: {}", e.getClass().getSimpleName()); // the message may hold the number
        }
    }

    private String codeHash(String challengeId, String code) {
        return cipher.hash(challengeId + ":" + code);
    }
}
