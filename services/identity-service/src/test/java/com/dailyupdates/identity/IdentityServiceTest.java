package com.dailyupdates.identity;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import com.dailyupdates.common.clients.SmsSender;
import com.dailyupdates.common.events.OutboxEntry;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.security.Role;
import com.dailyupdates.common.test.Api;
import com.dailyupdates.common.test.Api.Reply;
import com.dailyupdates.common.test.EventContracts;
import com.dailyupdates.common.test.TestInfrastructure;
import com.dailyupdates.identity.application.People;
import com.dailyupdates.identity.domain.Session;
import com.nimbusds.jwt.SignedJWT;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "app.identity.resend-after=1s")
@AutoConfigureMockMvc
@ActiveProfiles("local")
@Import(IdentityServiceTest.Fakes.class)
@ContextConfiguration(initializers = TestInfrastructure.class)
class IdentityServiceTest {

    static final Map<String, People.Person> PEOPLE = new ConcurrentHashMap<>();
    static final Map<String, String> CODES = new ConcurrentHashMap<>();

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        People people() {
            return new People() {
                @Override
                public Optional<Person> findByPhone(String phone) {
                    return Optional.ofNullable(PEOPLE.get(phone));
                }

                @Override
                public Optional<Person> activate(String personId) {
                    return PEOPLE.values().stream().filter(person -> person.id().equals(personId)).findFirst();
                }
            };
        }

        @Bean
        @Primary
        SmsSender sms() {
            return (phone, template, variables) -> CODES.put(phone, variables.get("code"));
        }
    }

    @Autowired MockMvc mvc;
    @Autowired MongoTemplate mongo;
    @Autowired StringRedisTemplate redis;
    @Autowired KafkaTemplate<String, String> kafka;

    Api api;
    final String phone = "+91" + (5_000_000_000L + Math.floorMod(UUID.randomUUID().getMostSignificantBits(), 999_999_999L));
    final People.Person rohan = new People.Person(UUID.randomUUID().toString(), "org", "Rohan Deshmukh", Role.EMPLOYEE);

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
        PEOPLE.put(phone, rohan);
    }

    @Test
    void signsInWithACodeThatWorksOnce() throws Exception {
        String challenge = requestCode(phone).get("challengeId");
        String code = codeFor(phone);
        Reply reply = exchange(challenge, code);
        assertThat(reply.status()).isEqualTo(200);
        assertThat(reply.json().path("person").path("role").asString()).isEqualTo("EMPLOYEE");
        assertThat(reply.json().path("accessTokenExpiresInSeconds").asInt()).isEqualTo(600);

        var claims = SignedJWT.parse(reply.get("accessToken")).getJWTClaimsSet();
        assertThat(claims.getSubject()).isEqualTo(rohan.id());
        assertThat(claims.getStringClaim("org")).isEqualTo("org");
        assertThat(claims.getAudience()).containsExactly("daily-updates");

        assertThat(exchange(challenge, code).code()).isEqualTo("WRONG_CODE");
    }

    @Test
    void tellsOthersWhenASessionEnds() {
        Reply reply = exchange(requestCode(phone).get("challengeId"), codeFor(phone));
        api.post("Bearer " + reply.get("accessToken"), "/v1/auth/logout", null);
        var event = mongo.findOne(Query.query(Criteria.where("aggregateid").is(rohan.id())), OutboxEntry.class);
        assertThat(event.type()).isEqualTo("SESSION_ENDED");
        assertThat(EventContracts.problems(event.aggregatetype(), event.payload())).isEmpty();
    }

    @Test
    void givesOtherServicesTokensForTheirSecret() throws Exception {
        Reply reply = api.post(basic("updates-service", "local-only-updates-service-secret-0001"), "/internal/service-tokens", null);
        var claims = SignedJWT.parse(reply.get("accessToken")).getJWTClaimsSet();
        assertThat(claims.getSubject()).isEqualTo("updates-service");
        assertThat(claims.getAudience()).containsExactly("daily-updates-internal");
        assertThat(api.get("Bearer " + reply.get("accessToken"), "/v1/auth/sessions").status()).isEqualTo(403);

        assertThat(api.post(basic("updates-service", "wrong"), "/internal/service-tokens", null).status()).isEqualTo(401);
        assertThat(api.post(basic("media-service", "local-only-updates-service-secret-0001"), "/internal/service-tokens", null).status()).isEqualTo(401);
        assertThat(api.post(null, "/internal/service-tokens", null).status()).isEqualTo(401);
    }

    private static String basic(String service, String secret) {
        return "Basic " + java.util.Base64.getEncoder().encodeToString((service + ":" + secret).getBytes());
    }

    @Test
    void unknownNumbersGetTheSameReply() {
        Reply known = requestCode(phone);
        Reply unknown = requestCode("+915550999999");
        assertThat(unknown.status()).isEqualTo(known.status()).isEqualTo(202);
        assertThat(unknown.json().propertyNames()).isEqualTo(known.json().propertyNames());
        assertThat(CODES).doesNotContainKey("+915550999999");
        assertThat(api.post(null, "/v1/auth/otp", "{\"phone\":\"12345\"}").status()).isEqualTo(400);
    }

    @Test
    void stopsGuessingAfterFiveTries() throws Exception {
        String challenge = requestCode(phone).get("challengeId");
        String code = codeFor(phone);
        String wrong = code.equals("000000") ? "000001" : "000000";
        try (var pool = Executors.newFixedThreadPool(5)) {
            List<Callable<Reply>> guesses = IntStream.range(0, 5).<Callable<Reply>>mapToObj(i -> () -> exchange(challenge, wrong)).toList();
            assertThat(pool.invokeAll(guesses)).allSatisfy(guess -> assertThat(guess.get().status()).isEqualTo(401));
        }
        assertThat(exchange(challenge, code).status()).isEqualTo(401); // the right code no longer works
    }

    @Test
    void limitsHowOftenCodesAreSent() throws Exception {
        assertThat(requestCode(phone).status()).isEqualTo(202);
        assertThat(requestCode(phone).code()).isEqualTo("TOO_MANY_CODES");
        for (int i = 0; i < 4; i++) {
            Thread.sleep(1100);
            assertThat(requestCode(phone).status()).isEqualTo(202);
        }
        Thread.sleep(1100);
        assertThat(requestCode(phone).status()).isEqualTo(429); // five an hour
    }

    @Test
    void refreshTokensWorkOnceAndReuseEndsTheSession() {
        Reply signedIn = signIn();
        Reply renewed = refresh(signedIn.get("refreshToken"));
        assertThat(renewed.status()).isEqualTo(200);
        assertThat(api.get(bearer(renewed), "/v1/auth/sessions").json().path("items").size()).isEqualTo(1);

        assertThat(refresh(signedIn.get("refreshToken")).status()).isEqualTo(401); // stolen copy
        assertThat(refresh(renewed.get("refreshToken")).status()).isEqualTo(401);  // so the real one stops too
        assertThat(redis.hasKey("revoked:session:" + sessionId(signedIn))).isTrue();
        assertThat(refresh("r1.made-up").status()).isEqualTo(401);
    }

    @Test
    void refreshTokensAreStoredOnlyAsHashes() {
        String token = signIn().get("refreshToken");
        assertThat(mongo.findAll(org.bson.Document.class, "refreshTokens")).isNotEmpty()
                .allSatisfy(saved -> assertThat(saved.toJson()).doesNotContain(token));
        assertThat(mongo.findAll(org.bson.Document.class, "signingKeys")).hasSize(1)
                .allSatisfy(key -> assertThat(key.toJson()).doesNotContain("\"d\"").doesNotContain("P-256"));
    }

    @Test
    void peopleManageTheirOwnDevices() throws Exception {
        Reply first = signIn();
        Thread.sleep(1100);
        Reply second = signIn();
        assertThat(api.get(bearer(second), "/v1/auth/sessions").json().path("items").size()).isEqualTo(2);

        PEOPLE.put("+915550000009", new People.Person("someone-else", "org", "Other", Role.EMPLOYEE));
        String challenge = requestCode("+915550000009").get("challengeId");
        Reply other = exchange(challenge, codeFor("+915550000009"));
        assertThat(api.delete(bearer(other), "/v1/auth/sessions/" + sessionId(first)).status()).isEqualTo(404);

        assertThat(api.delete(bearer(second), "/v1/auth/sessions/" + sessionId(first)).status()).isEqualTo(204);
        assertThat(refresh(first.get("refreshToken")).status()).isEqualTo(401);
        assertThat(api.post(bearer(second), "/v1/auth/logout", null).status()).isEqualTo(204);
        assertThat(refresh(second.get("refreshToken")).status()).isEqualTo(401);
        assertThat(api.get(null, "/v1/auth/sessions").status()).isEqualTo(401);
    }

    @Test
    void deactivationEndsEverySessionAndRoleChangesApplyOnRefresh() throws Exception {
        Reply signedIn = signIn();
        send("MANAGER", "ACTIVE");
        Awaitility.await().untilAsserted(() ->
                assertThat(mongo.findById(sessionId(signedIn), Session.class).role()).isEqualTo(Role.MANAGER));
        Reply renewed = refresh(signedIn.get("refreshToken"));
        assertThat(SignedJWT.parse(renewed.get("accessToken")).getJWTClaimsSet().getStringClaim("role")).isEqualTo("MANAGER");

        send("MANAGER", "DEACTIVATED");
        Awaitility.await().untilAsserted(() -> assertThat(refresh(renewed.get("refreshToken")).status()).isEqualTo(401));
        assertThat(redis.hasKey("revoked:session:" + sessionId(signedIn))).isTrue();
    }

    @Test
    void publishesOnlyPublicKeys() {
        Reply keys = api.get(null, "/internal/.well-known/jwks.json");
        assertThat(keys.status()).isEqualTo(200);
        assertThat(keys.text()).contains("\"kid\"").doesNotContain("\"d\"");
    }

    private Reply requestCode(String number) {
        return api.post(null, "/v1/auth/otp", "{\"phone\":\"" + number + "\"}");
    }

    private Reply exchange(String challenge, String code) {
        return api.post(null, "/v1/auth/token", """
                {"challengeId":"%s","code":"%s","deviceName":"Pixel 9"}""".formatted(challenge, code));
    }

    private Reply refresh(String token) {
        return api.post(null, "/v1/auth/refresh", "{\"refreshToken\":\"" + token + "\"}");
    }

    private Reply signIn() {
        CODES.remove(phone);
        String challenge = requestCode(phone).get("challengeId");
        return exchange(challenge, codeFor(phone));
    }

    private static String codeFor(String number) {
        return Awaitility.await().until(() -> CODES.get(number), code -> code != null);
    }

    private static String bearer(Reply reply) {
        return "Bearer " + reply.get("accessToken");
    }

    private static String sessionId(Reply reply) {
        try {
            return SignedJWT.parse(reply.get("accessToken")).getJWTClaimsSet().getStringClaim("sid");
        } catch (java.text.ParseException e) {
            throw new IllegalStateException(e);
        }
    }

    private void send(String role, String status) {
        kafka.send(Topics.PERSON, rohan.id(), """
                {"eventId":"%s","type":"PERSON_CHANGED","occurredAt":"2026-12-24T05:00:00Z","organisationId":"org","actorId":"a",
                 "data":{"id":"%s","name":"Rohan","role":"%s","status":"%s","startingProjectIds":[],"version":1}}"""
                .formatted(UUID.randomUUID(), rohan.id(), role, status));
    }
}
