package com.dailyupdates.location;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import com.dailyupdates.common.directory.OrganisationCopy;
import com.dailyupdates.common.directory.PersonCopy;
import com.dailyupdates.common.directory.ProjectCopy;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.events.contract.DaysOff;
import com.dailyupdates.common.events.contract.PersonSnapshot;
import com.dailyupdates.common.security.Role;
import com.dailyupdates.common.test.Api;
import com.dailyupdates.common.test.Api.Reply;
import com.dailyupdates.common.test.TestEvents;
import com.dailyupdates.common.test.TestInfrastructure;
import com.dailyupdates.common.test.TestTokens;
import com.dailyupdates.location.application.AreaNames;
import com.dailyupdates.location.domain.ConsentRecord;
import com.dailyupdates.location.domain.Position;
import org.awaitility.Awaitility;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.adapter.RecordFilterStrategy;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
@ContextConfiguration(initializers = TestInfrastructure.class)
@Import({TestTokens.class, LocationServiceTest.Fakes.class})
@ExtendWith(OutputCaptureExtension.class)
class LocationServiceTest {

    /** How often each latitude was looked up. */
    static final Map<Double, Integer> LOOKUPS = new ConcurrentHashMap<>();
    static final double SLOW = 1.5, NAMELESS = 2.5;

    @TestConfiguration
    static class Fakes {
        @Bean
        RecordFilterStrategy<Object, Object> onlyFromThisRun() {
            return TestEvents.onlyFromThisRun();
        }

        @Bean
        @Primary
        AreaNames names() {
            return (lat, lng) -> {
                LOOKUPS.merge(lat, 1, Integer::sum);
                if (lat == SLOW) {
                    try {
                        Thread.sleep(10_000);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return Optional.empty(); // cancelled, and Google's client finds nothing then either
                    }
                }
                return lat == NAMELESS ? Optional.empty() : Optional.of(new AreaNames.Area("Area " + lat, "Pune"));
            };
        }
    }

    @Autowired MockMvc mvc;
    @Autowired MongoTemplate mongo;
    @Autowired StringRedisTemplate redis;
    @Autowired KafkaTemplate<String, String> kafka;

    // A new organisation for each test: Meera manages Rohan and Neha. Dev manages Vikram
    final String org = UUID.randomUUID().toString();
    final String meera = "meera-" + org, rohan = "rohan-" + org, neha = "neha-" + org, dev = "dev-" + org, vikram = "vikram-" + org,
            admin = "admin-" + org;
    final String asMeera = TestTokens.person(meera, org, Role.MANAGER);
    final String asRohan = TestTokens.person(rohan, org, Role.EMPLOYEE);
    final String asNeha = TestTokens.person(neha, org, Role.EMPLOYEE);
    final String asDev = TestTokens.person(dev, org, Role.MANAGER);
    final String asVikram = TestTokens.person(vikram, org, Role.EMPLOYEE);
    final String asAdmin = TestTokens.person(admin, org, Role.ADMIN);
    final String move = "move-" + org, secret = "secret-" + org;

    // A time zone where it is now between 12:00 and 13:00, so the tests work at any time of day
    final ZoneId zone = ZoneOffset.ofHours(12 - OffsetDateTime.now(ZoneOffset.UTC).getHour());
    final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

    Api api;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
        workHours(9, 18, List.of(DayOfWeek.values()));
        mongo.insertAll(List.of(person(admin, "Sameer", Role.ADMIN, null), person(meera, "Meera", Role.MANAGER, admin),
                person(rohan, "Rohan", Role.EMPLOYEE, meera), person(neha, "neha", Role.EMPLOYEE, meera),
                person(dev, "Dev", Role.MANAGER, null), person(vikram, "Vikram", Role.EMPLOYEE, dev),
                new ProjectCopy(move, org, "Warehouse move", meera, "ACTIVE", List.of(rohan, vikram), 1),
                new ProjectCopy(secret, org, "Secret", dev, "ACTIVE", List.of(vikram), 1)));
    }

    @Test
    void sharesAfterConsentUntilWorkEnds() {
        JsonNode before = api.get(asRohan, "/v1/location/me").json();
        assertThat(before.path("consent").isNull()).isTrue();
        assertThat(before.path("state").asString()).isEqualTo("OFF");
        assertThat(ping(asRohan, 18.5, now).json().path("accepted").asInt()).isZero(); // nothing is kept without consent
        assertThat(turn(asRohan, true).code()).isEqualTo("CONSENT_REQUIRED");

        JsonNode allowed = consent(asRohan, "ALLOWED", "v1").json();
        assertThat(allowed.path("sharing").asBoolean()).isTrue();
        assertThat(allowed.path("state").asString()).isEqualTo("NO_POSITION");
        assertThat(allowed.path("manager").path("name").asString()).isEqualTo("Meera");

        Reply sent = ping(asRohan, 18.5308, Instant.now());
        assertThat(sent.status()).isEqualTo(202);
        assertThat(sent.json().path("accepted").asInt()).isEqualTo(1);
        Instant until = Instant.parse(sent.get("sharingUntil"));
        assertThat(until.atZone(zone).toLocalTime()).isEqualTo(LocalTime.of(18, 0));
        assertThat(redis.getExpire("location:live:" + rohan)).isBetween(Duration.between(now, until).toSeconds() - 30, Duration.between(now, until).toSeconds() + 2);

        JsonNode me = api.get(asRohan, "/v1/location/me").json();
        assertThat(me.path("state").asString()).isEqualTo("SHARING");
        assertThat(Instant.parse(me.path("lastSentAt").asString())).isAfterOrEqualTo(now);

        JsonNode team = team(asMeera);
        assertThat(team.path("sharing").asInt()).isEqualTo(1);
        assertThat(team.path("total").asInt()).isEqualTo(2);
        assertThat(team.path("people").get(0).path("name").asString()).isEqualTo("neha");
        assertThat(team.path("people").get(0).path("state").asString()).isEqualTo("OFF");
        assertThat(team.path("people").get(0).path("lat").isNull()).isTrue();
        assertThat(team.path("people").get(1).path("lat").asDouble()).isEqualTo(18.5308);
        assertThat(team.path("people").get(1).path("area").asString()).isEqualTo("Area 18.5308");
        assertThat(team.path("people").get(1).path("city").asString()).isEqualTo("Pune");
    }

    @Test
    void turningOffHidesAtOnceAndOldPositionsStayHidden() {
        share(rohan, 18.1);
        JsonNode off = turn(asRohan, false).json();
        assertThat(off.path("sharing").asBoolean()).isFalse();
        assertThat(off.path("sharingUntil").isNull()).isTrue();
        JsonNode seen = person(asMeera, rohan).json();
        assertThat(seen.path("state").asString()).isEqualTo("OFF");
        assertThat(seen.path("lat").isNull()).isTrue();
        assertThat(seen.path("changedAt").isNull()).isFalse();
        assertThat(ping(asRohan, 18.2, Instant.now()).json().path("accepted").asInt()).isZero();

        // Even if the old position were still in Redis
        redis.opsForValue().set("location:live:" + rohan, "{\"personId\":\"%s\",\"lat\":18.1,\"lng\":73.8,\"recordedAt\":\"%s\"}".formatted(rohan, now));
        assertThat(person(asMeera, rohan).json().path("lat").isNull()).isTrue();
        Instant whileOff = Instant.now();
        turn(asRohan, true);
        assertThat(person(asMeera, rohan).json().path("state").asString()).isEqualTo("NO_POSITION");
        assertThat(ping(asRohan, 18.3, whileOff.minusMillis(5)).json().path("accepted").asInt()).isZero(); // recorded while it was off
        assertThat(ping(asRohan, 18.4, Instant.now()).json().path("accepted").asInt()).isEqualTo(1);
        assertThat(person(asMeera, rohan).json().path("lat").asDouble()).isEqualTo(18.4);
    }

    @Test
    void nothingIsKeptOrShownOutsideWorkHours() {
        allowedSince(rohan, Duration.ofHours(23));
        // It is just past 12 here, so work started at 9 today
        JsonNode reply = pings(asRohan, List.of(at(18.1, now.minus(Duration.ofHours(5))), at(18.2, now.minus(Duration.ofHours(2))),
                at(18.3, now.minus(Duration.ofMinutes(1))), at(18.4, now.plus(Duration.ofHours(1))), at(18.5, now.minus(Duration.ofDays(3))))).json();
        assertThat(reply.path("accepted").asInt()).isEqualTo(2);
        assertThat(reply.path("discarded").asInt()).isEqualTo(3);
        assertThat(history(rohan)).containsExactly(18.2, 18.3);
        assertThat(person(asMeera, rohan).json().path("lat").asDouble()).isEqualTo(18.3);

        workHours(9, 11, List.of(DayOfWeek.values())); // work is over now
        assertThat(person(asMeera, rohan).json().path("state").asString()).isEqualTo("OUTSIDE_WORK_HOURS");
        assertThat(person(asMeera, rohan).json().path("lat").isNull()).isTrue();
        assertThat(team(asMeera).path("sharing").asInt()).isZero();
        Reply late = ping(asRohan, 18.6, Instant.now());
        assertThat(late.json().path("accepted").asInt()).isZero();
        assertThat(late.json().path("sharingUntil").isNull()).isTrue();

        workHours(9, 18, List.of(now.atZone(zone).getDayOfWeek().plus(1))); // a day off
        assertThat(ping(asRohan, 18.7, Instant.now()).json().path("accepted").asInt()).isZero();
        assertThat(api.get(asRohan, "/v1/location/me").json().path("state").asString()).isEqualTo("OUTSIDE_WORK_HOURS");
    }

    @Test
    void nothingIsKeptOrShownOnLeaveOrAHoliday() {
        share(rohan, 18.1);
        share(neha, 19.1);
        LocalDate today = LocalDate.ofInstant(now, zone);
        daysOff("PERSON_DAYS_OFF_CHANGED", rohan, List.of(today), 2);
        eventually(() -> assertThat(person(asMeera, rohan).json().path("state").asString()).isEqualTo("OUTSIDE_WORK_HOURS"));
        assertThat(person(asMeera, rohan).json().path("lat").isNull()).isTrue();
        assertThat(ping(asRohan, 18.2, Instant.now()).json().path("accepted").asInt()).isZero();
        assertThat(history(rohan)).containsExactly(18.1);
        assertThat(team(asMeera).path("sharing").asInt()).isEqualTo(1); // Neha is at work

        daysOff("PERSON_DAYS_OFF_CHANGED", rohan, List.of(), 1); // old news
        daysOff("HOLIDAYS_CHANGED", org, List.of(today), 1);
        eventually(() -> assertThat(team(asMeera).path("sharing").asInt()).isZero());
        assertThat(person(asMeera, rohan).json().path("state").asString()).isEqualTo("OUTSIDE_WORK_HOURS");
        assertThat(ping(asNeha, 19.2, Instant.now()).json().path("accepted").asInt()).isZero();

        daysOff("HOLIDAYS_CHANGED", org, List.of(today.plusDays(1)), 2);
        daysOff("PERSON_DAYS_OFF_CHANGED", rohan, List.of(today.minusDays(1), today.plusDays(1)), 3);
        eventually(() -> assertThat(ping(asRohan, 18.3, Instant.now()).json().path("accepted").asInt()).isEqualTo(1));
        eventually(() -> assertThat(team(asMeera).path("sharing").asInt()).isEqualTo(2));
    }

    @Test
    void aBatchSentTwiceOrAtTheSameTimeCountsOnce() throws Exception {
        allowedSince(rohan, Duration.ofHours(2));
        List<String> batch = IntStream.range(0, 30).mapToObj(i -> at(18 + i / 100.0, now.minusSeconds(3000 - i * 60L))).toList();
        int accepted = 0;
        try (var pool = Executors.newFixedThreadPool(5)) {
            var calls = IntStream.range(0, 5).mapToObj(i -> pool.submit(() -> pings(asRohan, batch))).toList();
            for (var call : calls) {
                assertThat(call.get().status()).isEqualTo(202);
                accepted += call.get().json().path("accepted").asInt();
            }
        }
        assertThat(accepted).isEqualTo(30);
        assertThat(history(rohan)).hasSize(30);
        assertThat(person(asMeera, rohan).json().path("lat").asDouble()).isEqualTo(18.29);
    }

    @Test
    void aFastPhoneClockDoesNotBlockLaterPositions() {
        allowedSince(rohan, Duration.ofHours(1));
        assertThat(ping(asRohan, 18.1, Instant.now().plusSeconds(120)).json().path("accepted").asInt()).isEqualTo(1);
        assertThat(ping(asRohan, 18.2, Instant.now().plusSeconds(121)).json().path("accepted").asInt()).isEqualTo(1);
        assertThat(Instant.parse(person(asMeera, rohan).json().path("updatedAt").asString())).isBeforeOrEqualTo(Instant.now());
    }

    @Test
    void decliningStopsSharingAndDeletesTheHistoryButKeepsTheRecord() {
        share(rohan, 18.1);
        consent(asRohan, "ALLOWED", "v1"); // the same answer again
        assertThat(records(rohan)).hasSize(1);
        turn(asRohan, false);
        assertThat(consent(asRohan, "ALLOWED", "v2").json().path("sharing").asBoolean()).isFalse(); // stays off
        turn(asRohan, true);

        assertThat(consent(asRohan, "DECLINED", "v2").json().path("sharing").asBoolean()).isFalse();
        assertThat(history(rohan)).isEmpty();
        assertThat(redis.hasKey("location:live:" + rohan)).isFalse();
        assertThat(turn(asRohan, true).code()).isEqualTo("CONSENT_REQUIRED");
        assertThat(records(rohan)).extracting(record -> record.choice() + " " + record.textVersion())
                .containsExactly("ALLOWED v1", "ALLOWED v2", "DECLINED v2");
        assertThat(consent(asRohan, "ALLOWED", "v2").json().path("sharing").asBoolean()).isTrue();
    }

    @Test
    void peopleCanDeleteTheirOwnHistory() {
        share(rohan, 18.1);
        share(neha, 18.2);
        assertThat(api.delete(asRohan, "/v1/location/me/history").status()).isEqualTo(204);
        assertThat(history(rohan)).isEmpty();
        assertThat(history(neha)).hasSize(1);
        assertThat(person(asMeera, rohan).json().path("state").asString()).isEqualTo("SHARING"); // still sharing
    }

    @Test
    void onlyTheManagerAndAdminsCanLook() {
        share(rohan, 18.1);
        assertThat(person(asMeera, rohan).status()).isEqualTo(200);
        assertThat(person(asAdmin, rohan).status()).isEqualTo(200);
        assertThat(person(asRohan, rohan).status()).isEqualTo(200); // their own
        assertThat(person(asNeha, rohan).status()).isEqualTo(404);
        assertThat(person(asDev, rohan).status()).isEqualTo(404);
        assertThat(person(TestTokens.person("x", "another-org", Role.ADMIN), rohan).status()).isEqualTo(404);
        assertThat(api.get(asRohan, "/v1/location/team").code()).isEqualTo("NOT_ALLOWED");
        assertThat(api.get(null, "/v1/location/team").status()).isEqualTo(401);
        assertThat(team(asDev).path("sharing").asInt()).isZero();
        assertThat(team(asAdmin).path("total").asInt()).isEqualTo(5);
        assertThat(api.get(asMeera, "/v1/location/team?projectId=" + secret).status()).isEqualTo(404);
        JsonNode onProject = api.get(asMeera, "/v1/location/team?projectId=" + move).json();
        assertThat(onProject.path("total").asInt()).isEqualTo(1); // Vikram is on it too, but not in Meera's team
    }

    @Test
    void everyLookIsRecorded() {
        share(rohan, 18.1);
        person(asRohan, rohan);
        api.get(asRohan, "/v1/location/me");
        assertThat(looks(rohan)).isEmpty(); // looking at yourself doesn't count
        team(asMeera);
        team(asMeera);
        person(asAdmin, rohan);
        assertThat(looks(rohan)).extracting(look -> look.getString("viewerId")).containsExactlyInAnyOrder(meera, admin);
        assertThat(looks(rohan).stream().filter(look -> look.getString("viewerId").equals(meera)).findFirst().orElseThrow()
                .getInteger("views")).isGreaterThanOrEqualTo(1);
        assertThat(looks(neha)).isEmpty(); // she shared nothing, so nothing was seen
    }

    @Test
    void peopleWhoLeaveAreForgotten() {
        share(rohan, 18.1);
        new TestEvents(kafka, org).send(Topics.PERSON, rohan, "PERSON_DEACTIVATED", admin,
                new PersonSnapshot(rohan, "Rohan", "EMPLOYEE", meera, "DEACTIVATED", List.of(), 2));
        Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(person(asMeera, rohan).status()).isEqualTo(404);
            assertThat(history(rohan)).isEmpty();
            assertThat(redis.hasKey("location:live:" + rohan)).isFalse();
        });
        assertThat(ping(asRohan, 18.2, Instant.now()).json().path("accepted").asInt()).isZero();
        assertThat(team(asMeera).path("total").asInt()).isEqualTo(1);
        assertThat(records(rohan)).hasSize(1);
    }

    @Test
    void namesAreLookedUpOncePerPositionAndNeverHoldUpTheMap() {
        share(rohan, 3.25);
        team(asMeera);
        team(asMeera);
        person(asAdmin, rohan);
        assertThat(LOOKUPS.get(3.25)).isEqualTo(1);
        share(neha, 3.25); // the same place, but another person's name isn't reused
        assertThat(person(asMeera, neha).get("area")).isEqualTo("Area 3.25");
        assertThat(LOOKUPS.get(3.25)).isEqualTo(2);

        ping(asRohan, SLOW, Instant.now());
        ping(asNeha, NAMELESS, Instant.now());
        long start = System.nanoTime();
        JsonNode team = team(asMeera);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(4));
        assertThat(team.path("sharing").asInt()).isEqualTo(2);
        assertThat(team.path("people").get(1).path("lat").asDouble()).isEqualTo(SLOW);
        assertThat(team.path("people").get(1).path("area").isNull()).isTrue();
    }

    @Test
    void largeTeamsGetAMapWithoutNames() {
        List<Object> people = new ArrayList<>();
        IntStream.range(0, 51).forEach(i -> people.add(person("p" + i + "-" + org, "Person " + i, Role.EMPLOYEE, dev)));
        mongo.insertAll(people);
        IntStream.range(0, 51).forEach(i -> share("p" + i + "-" + org, 4.75));
        assertThat(team(asDev).path("sharing").asInt()).isEqualTo(51);
        assertThat(LOOKUPS).doesNotContainKey(4.75);
    }

    @Test
    void coordinatesNeverReachTheLogs(CapturedOutput output) {
        share(rohan, 17.123456);
        team(asMeera);
        assertThat(api.post(asRohan, "/v1/location/pings", "{\"pings\":[{\"lat\":97.123456,\"lng\":73.8,\"recordedAt\":\"%s\"}]}".formatted(now)).code()).isEqualTo("INVALID_INPUT");
        assertThat(api.post(asRohan, "/v1/location/pings", "{\"pings\":[{\"lat\":17.123456,\"lng\":\"here\",\"recordedAt\":\"x\"}]}").status()).isEqualTo(400);
        assertThat(api.post(asRohan, "/v1/location/pings", "{\"pings\":[]}").status()).isEqualTo(400);
        assertThat(api.post(asRohan, "/v1/location/pings", "{\"pings\":[null]}").status()).isEqualTo(400);
        assertThat(output.toString()).doesNotContain("7.123456");
    }

    // Helpers

    private void share(String personId, double lat) {
        String token = TestTokens.person(personId, org, Role.EMPLOYEE);
        consent(token, "ALLOWED", "v1");
        assertThat(ping(token, lat, Instant.now()).json().path("accepted").asInt()).isEqualTo(1);
    }

    private void daysOff(String type, String id, List<LocalDate> dates, long version) {
        new TestEvents(kafka, org).send(Topics.DAY_OFF, id, type, admin, new DaysOff(id, dates, version));
    }

    private static void eventually(org.awaitility.core.ThrowingRunnable check) {
        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(check);
    }

    /** As if they allowed it earlier today. */
    private void allowedSince(String personId, Duration ago) {
        consent(TestTokens.person(personId, org, Role.EMPLOYEE), "ALLOWED", "v1");
        mongo.updateFirst(Query.query(Criteria.where("_id").is(personId)),
                Update.update("changedAt", now.minus(ago)), "sharingStates");
    }

    private Reply consent(String token, String choice, String textVersion) {
        Reply reply = api.post(token, "/v1/location/consent", "{\"choice\":\"%s\",\"textVersion\":\"%s\"}".formatted(choice, textVersion));
        assertThat(reply.status()).isEqualTo(200);
        return reply;
    }

    private Reply turn(String token, boolean on) {
        return api.put(token, "/v1/location/sharing", null, "{\"on\":" + on + "}");
    }

    private Reply ping(String token, double lat, Instant recordedAt) {
        return pings(token, List.of(at(lat, recordedAt)));
    }

    private Reply pings(String token, List<String> pings) {
        return api.post(token, "/v1/location/pings", "{\"pings\":[" + String.join(",", pings) + "]}");
    }

    private static String at(double lat, Instant recordedAt) {
        return "{\"lat\":%s,\"lng\":73.8475,\"accuracyMetres\":18,\"recordedAt\":\"%s\"}".formatted(lat, recordedAt);
    }

    private JsonNode team(String token) {
        Reply reply = api.get(token, "/v1/location/team");
        assertThat(reply.status()).isEqualTo(200);
        return reply.json();
    }

    private Reply person(String token, String personId) {
        return api.get(token, "/v1/location/people/" + personId);
    }

    private List<Double> history(String personId) {
        return mongo.find(Query.query(Criteria.where("personId").is(personId)).with(Sort.by("recordedAt")),
                Position.class).stream().map(Position::lat).toList();
    }

    private List<ConsentRecord> records(String personId) {
        return mongo.find(Query.query(Criteria.where("personId").is(personId)).with(Sort.by("_id")), ConsentRecord.class);
    }

    private List<Document> looks(String personId) {
        return mongo.find(Query.query(Criteria.where("personIds").is(personId)), Document.class, "accessLogs");
    }

    private PersonCopy person(String id, String name, Role role, String managerId) {
        return new PersonCopy(id, org, name, role, managerId, "ACTIVE", 1);
    }

    private void workHours(int from, int to, List<DayOfWeek> days) {
        mongo.save(new OrganisationCopy(org, "Org", zone.getId(), days, LocalTime.of(from, 0), LocalTime.of(to, 0), LocalTime.of(10, 0), 1));
    }
}
