package com.dailyupdates.dashboard;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import com.dailyupdates.common.directory.OrganisationCopy;
import com.dailyupdates.common.directory.PersonCopy;
import com.dailyupdates.common.directory.ProjectCopy;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.events.contract.PersonSnapshot;
import com.dailyupdates.common.events.contract.DaysOff;
import com.dailyupdates.common.events.contract.TaskSnapshot;
import com.dailyupdates.common.events.contract.ThreadEntry;
import com.dailyupdates.common.security.Role;
import com.dailyupdates.common.test.Api;
import com.dailyupdates.common.test.Api.Reply;
import com.dailyupdates.common.test.TestEvents;
import com.dailyupdates.common.test.TestInfrastructure;
import com.dailyupdates.common.test.TestTokens;
import com.dailyupdates.dashboard.domain.DayPost;
import com.dailyupdates.dashboard.domain.TaskCopy;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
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
@Import({TestTokens.class, DashboardServiceTest.Filter.class})
class DashboardServiceTest {

    @TestConfiguration
    static class Filter {
        @Bean
        RecordFilterStrategy<Object, Object> onlyFromThisRun() {
            return TestEvents.onlyFromThisRun();
        }
    }

    @Autowired MockMvc mvc;
    @Autowired MongoTemplate mongo;
    @Autowired KafkaTemplate<String, String> kafka;

    // A new organisation for each test: Meera manages Rohan, Neha and Kavya. Dev manages Vikram
    final String org = UUID.randomUUID().toString();
    final String meera = "meera-" + org, rohan = "rohan-" + org, neha = "neha-" + org, kavya = "kavya-" + org,
            dev = "dev-" + org, vikram = "vikram-" + org, admin = "admin-" + org;
    final String asMeera = TestTokens.person(meera, org, Role.MANAGER);
    final String asRohan = TestTokens.person(rohan, org, Role.EMPLOYEE);
    final String asDev = TestTokens.person(dev, org, Role.MANAGER);
    final String asAdmin = TestTokens.person(admin, org, Role.ADMIN);
    final String move = "move-" + org, rollout = "rollout-" + org, secret = "secret-" + org;
    final String scanners = "scanners-" + org, racks = "racks-" + org, checklist = "checklist-" + org;

    // A time zone where it is now about noon, so the tests work at any time of day
    final ZoneId zone = ZoneOffset.ofHours(12 - OffsetDateTime.now(ZoneOffset.UTC).getHour());
    final LocalDate today = LocalDate.now(zone);
    final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

    Api api;
    TestEvents events;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
        events = new TestEvents(kafka, org);
        workingDays(List.of(DayOfWeek.values()));
        mongo.insertAll(List.of(
                person(admin, "Sameer", Role.ADMIN, null), person(meera, "Meera", Role.MANAGER, admin),
                person(rohan, "Rohan", Role.EMPLOYEE, meera), person(neha, "neha", Role.EMPLOYEE, meera),
                person(kavya, "Kavya", Role.EMPLOYEE, meera),
                person(dev, "Dev", Role.MANAGER, null), person(vikram, "Vikram", Role.EMPLOYEE, dev),
                new ProjectCopy(move, org, "Warehouse move", meera, "ACTIVE", List.of(rohan, neha), 1),
                new ProjectCopy(rollout, org, "Store rollout", dev, "ACTIVE", List.of(rohan, vikram), 1),
                new ProjectCopy(secret, org, "Secret", dev, "ACTIVE", List.of(vikram), 1)));
    }

    @Test
    void showsWhoPostedWhoDidNotAndWhatIsBlocked() {
        task(scanners, move, rohan, "ON_TRACK", 1);
        task(racks, move, neha, "PENDING", 1);
        post(neha, racks, move, "ON_TRACK", today.minusDays(3), now.minus(3, ChronoUnit.DAYS), "Started");
        post(neha, racks, move, "ON_TRACK", today.minusDays(1), now.minus(1, ChronoUnit.DAYS), "Going well");
        post(rohan, scanners, move, "BLOCKED", today, now, "Out of label rolls.");
        post(rohan, scanners, move, "BLOCKED", today, now.plusSeconds(1), "Still out of label rolls.");
        task(scanners, move, rohan, "BLOCKED", 2);
        eventually(() -> assertThat(teamToday(asMeera).path("blockedTasks").asInt()).isEqualTo(1));
        eventually(() -> assertThat(teamToday(asMeera).path("blocked").get(0).path("note").asString()).isEqualTo("Still out of label rolls."));

        JsonNode day = teamToday(asMeera);
        assertThat(day.path("date").asString()).isEqualTo(today.toString());
        assertCounts(day, 3, 1, 1, 1, 0); // Rohan posted twice and counts once. Kavya has no tasks
        assertThat(day.path("notPosted").size()).isEqualTo(1);
        assertThat(day.path("notPosted").get(0).path("name").asString()).isEqualTo("neha");
        assertThat(day.path("notPosted").get(0).path("lastUpdateDate").asString()).isEqualTo(today.minusDays(1).toString());
        JsonNode blocked = day.path("blocked").get(0);
        assertThat(blocked.path("task").path("name").asString()).isEqualTo("Task " + scanners);
        assertThat(blocked.path("project").path("name").asString()).isEqualTo("Warehouse move");
        assertThat(blocked.path("person").path("name").asString()).isEqualTo("Rohan");
        assertThat(blocked.path("postedBy").path("name").asString()).isEqualTo("Rohan");
        assertThat(Instant.parse(blocked.path("writtenAt").asString())).isEqualTo(now.plusSeconds(1));
    }

    @Test
    void anOlderUpdateArrivingLateChangesNothing() {
        post(rohan, scanners, move, "COMPLETED", today, now, "Done");
        post(rohan, scanners, move, "ON_TRACK", today, now.minusSeconds(60), "Half done");
        post(rohan, racks, move, "ON_TRACK", today, now.minusSeconds(120), "Marker");
        eventually(() -> assertThat(personDay(asMeera, rohan, "").path("updated").asInt()).isEqualTo(2));
        // The late one was sent before the marker, but may be on another partition
        Awaitility.await().during(java.time.Duration.ofSeconds(1)).atMost(java.time.Duration.ofSeconds(5)).untilAsserted(() ->
                assertThat(personDay(asMeera, rohan, "").path("tasks").get(0).path("update").path("note").asString()).isEqualTo("Done"));
    }

    @Test
    void aBlockedTaskStaysUntilItIsUnblocked() {
        saveTask(scanners, move, rohan, "BLOCKED");
        savePost(rohan, scanners, move, "BLOCKED", today.minusDays(2), "Waiting for cables");
        assertThat(teamToday(asMeera).path("blocked").get(0).path("note").asString()).isEqualTo("Waiting for cables");
        assertCounts(teamToday(asMeera), 3, 0, 1, 2, 0);

        saveTask(scanners, move, neha, "BLOCKED"); // handed to Neha, who hasn't written anything
        JsonNode blocked = teamToday(asMeera).path("blocked").get(0);
        assertThat(blocked.path("person").path("name").asString()).isEqualTo("neha");
        assertThat(blocked.path("postedBy").path("name").asString()).isEqualTo("Rohan");

        for (String status : List.of("ON_TRACK", "COMPLETED", "CANCELLED")) {
            saveTask(scanners, move, rohan, status);
            assertThat(teamToday(asMeera).path("blockedTasks").asInt()).isZero();
        }
        mongo.remove(mongo.findById(DayPost.id(rohan, today.minusDays(2), scanners), DayPost.class));
        saveTask(scanners, move, rohan, "BLOCKED"); // the task's event came before the update's
        assertThat(teamToday(asMeera).path("blocked").get(0).path("note").isNull()).isTrue();
    }

    @Test
    void nobodyIsExpectedToPostOnADayOffOrInAnArchivedProject() {
        saveTask(scanners, move, rohan, "ON_TRACK");
        saveTask(racks, move, neha, "ON_TRACK");
        assertCounts(teamToday(asMeera), 3, 0, 2, 1, 0);

        workingDays(List.of(today.getDayOfWeek().plus(1)));
        savePost(rohan, scanners, move, "ON_TRACK", today, "Came in anyway");
        assertCounts(teamToday(asMeera), 3, 1, 0, 0, 2);

        workingDays(List.of(DayOfWeek.values()));
        saveTask(racks, move, neha, "BLOCKED");
        mongo.save(new ProjectCopy(move, org, "Warehouse move", meera, "ARCHIVED", List.of(rohan, neha), 2));
        assertCounts(teamToday(asMeera), 3, 1, 0, 2, 0);
        assertThat(teamToday(asMeera).path("blockedTasks").asInt()).isZero();
        assertThat(personDay(asMeera, neha, "").path("total").asInt()).isZero();
    }

    @Test
    void showsWhoIsOnLeaveAndExpectsNothingOnAHoliday() {
        saveTask(scanners, move, rohan, "ON_TRACK");
        saveTask(racks, move, neha, "ON_TRACK");
        daysOff("PERSON_DAYS_OFF_CHANGED", rohan, today);
        daysOff("PERSON_DAYS_OFF_CHANGED", vikram, today); // in another team
        eventually(() -> assertCounts(teamToday(asMeera), 3, 0, 1, 1, 1));
        assertThat(teamToday(asMeera).path("onLeave").findValuesAsString("name")).containsExactly("Rohan");
        assertThat(teamToday(asMeera).path("notPosted").findValuesAsString("name")).containsExactly("neha");

        daysOff("HOLIDAYS_CHANGED", org, today);
        eventually(() -> assertCounts(teamToday(asMeera), 3, 0, 0, 0, 3));
        assertThat(teamToday(asMeera).path("onLeave").findValuesAsString("name")).containsExactly("Rohan"); // the others have a holiday
        savePost(rohan, scanners, move, "ON_TRACK", today, "Came in anyway");
        assertCounts(teamToday(asMeera), 3, 1, 0, 0, 2);
        assertThat(teamToday(asMeera).path("onLeave").size()).isZero();
    }

    @Test
    void canBeLimitedToOneProject() {
        saveTask(scanners, move, rohan, "ON_TRACK");
        saveTask(racks, move, neha, "BLOCKED");
        saveTask(checklist, rollout, rohan, "BLOCKED");
        savePost(rohan, scanners, move, "ON_TRACK", today, null);
        savePost(rohan, checklist, rollout, "ON_TRACK", today.minusDays(4), null);
        assertCounts(teamToday(asMeera), 3, 1, 1, 1, 0);

        JsonNode inRollout = api.get(asMeera, "/v1/dashboard/team-today?projectId=" + rollout).json();
        assertCounts(inRollout, 1, 0, 1, 0, 0); // Vikram is on it too, but not in Meera's team
        assertThat(inRollout.path("notPosted").get(0).path("lastUpdateDate").asString()).isEqualTo(today.minusDays(4).toString());
        assertThat(inRollout.path("blocked").size()).isEqualTo(1);
        assertThat(inRollout.path("blocked").get(0).path("task").path("id").asString()).isEqualTo(checklist);
        assertCounts(api.get(asMeera, "/v1/dashboard/team-today?projectId=" + move).json(), 2, 1, 1, 0, 0);
    }

    @Test
    void everyoneSeesOnlyWhatTheyMay() {
        saveTask(scanners, move, rohan, "BLOCKED");
        assertThat(api.get(asRohan, "/v1/dashboard/team-today").code()).isEqualTo("NOT_ALLOWED");
        assertThat(api.get(null, "/v1/dashboard/team-today").status()).isEqualTo(401);
        assertThat(api.get(asMeera, "/v1/dashboard/team-today?projectId=" + secret).status()).isEqualTo(404);
        assertCounts(teamToday(asDev), 1, 0, 0, 1, 0);
        assertThat(teamToday(asDev).path("blockedTasks").asInt()).isZero();
        assertCounts(teamToday(asAdmin), 6, 0, 1, 5, 0); // everyone but the admin
        assertThat(teamToday(asAdmin).path("blockedTasks").asInt()).isEqualTo(1);

        assertThat(day(asMeera, rohan, "").status()).isEqualTo(200);
        assertThat(day(asAdmin, rohan, "").status()).isEqualTo(200);
        assertThat(day(asRohan, rohan, "").status()).isEqualTo(200); // their own
        assertThat(day(asRohan, neha, "").status()).isEqualTo(404);
        assertThat(day(asDev, rohan, "").status()).isEqualTo(404);
        assertThat(day(asMeera, "nobody", "").status()).isEqualTo(404);
        String outsider = TestTokens.person("x", "another-org", Role.ADMIN);
        assertThat(day(outsider, rohan, "").status()).isEqualTo(404);
        assertCounts(teamToday(outsider), 0, 0, 0, 0, 0);
    }

    @Test
    void peopleWhoLeftDropOutOfTheTeamButKeepTheirHistory() {
        savePost(rohan, scanners, move, "ON_TRACK", today, "Last day");
        events.send(Topics.PERSON, rohan, "PERSON_DEACTIVATED", admin,
                new PersonSnapshot(rohan, "Rohan", "EMPLOYEE", meera, "DEACTIVATED", List.of(), 2));
        eventually(() -> assertCounts(teamToday(asMeera), 2, 0, 0, 2, 0));
        assertThat(personDay(asMeera, rohan, "").path("updated").asInt()).isEqualTo(1);
    }

    @Test
    void showsOnePersonsDay() {
        saveTask(scanners, move, rohan, "ON_TRACK");
        saveTask(racks, move, rohan, "COMPLETED");
        saveTask(checklist, rollout, rohan, "PENDING");
        mongo.save(new TaskCopy("old-" + org, org, move, "Finished last week", rohan, "COMPLETED", today.minusDays(7), 1));
        savePost(rohan, scanners, move, "ON_TRACK", today, "8 of 12 tested");
        savePost(rohan, racks, move, "COMPLETED", today, null);
        savePost(rohan, scanners, move, "PENDING", today.minusDays(1), "Not started");

        JsonNode day = personDay(asMeera, rohan, "");
        assertThat(day.path("person").path("name").asString()).isEqualTo("Rohan");
        assertThat(day.path("total").asInt()).isEqualTo(3);
        assertThat(day.path("updated").asInt()).isEqualTo(2);
        assertThat(day.path("tasks").get(2).path("task").path("id").asString()).isEqualTo(checklist);
        assertThat(day.path("tasks").get(2).path("status").asString()).isEqualTo("PENDING");
        assertThat(day.path("tasks").get(2).path("update").isNull()).isTrue();
        assertThat(day.path("tasks").get(2).path("project").path("name").asString()).isEqualTo("Store rollout");

        JsonNode yesterday = personDay(asMeera, rohan, "?date=" + today.minusDays(1));
        assertThat(yesterday.path("total").isNull()).isTrue();
        assertThat(yesterday.path("tasks").size()).isEqualTo(1);
        assertThat(yesterday.path("tasks").get(0).path("status").asString()).isEqualTo("PENDING"); // as it was that day
        assertThat(day(asMeera, rohan, "?date=" + today.plusDays(1)).code()).isEqualTo("DATE_IN_FUTURE");
        assertThat(day(asMeera, rohan, "?date=yesterday").status()).isEqualTo(400);
    }

    @Test
    void longListsAreCutButCountedInFull() {
        mongo.insertAll(IntStream.range(0, 250).mapToObj(i -> person("p" + i + "-" + org, "Person %03d".formatted(i), Role.EMPLOYEE, dev)).toList());
        mongo.insertAll(IntStream.range(0, 250).mapToObj(i -> new TaskCopy("t" + i + "-" + org, org, secret, "T", "p" + i + "-" + org, "BLOCKED", today, 1)).toList());
        JsonNode day = teamToday(asDev);
        assertCounts(day, 251, 0, 250, 1, 0);
        assertThat(day.path("notPosted").size()).isEqualTo(200);
        assertThat(day.path("blockedTasks").asInt()).isEqualTo(250);
        assertThat(day.path("blocked").size()).isEqualTo(200);
    }

    private static void assertCounts(JsonNode day, int team, int posted, int notPosted, int withoutTasks, int off) {
        assertThat(List.of(day.path("teamSize").asInt(), day.path("peoplePosted").asInt(), day.path("peopleNotPosted").asInt(),
                day.path("peopleWithoutTasks").asInt(), day.path("peopleOff").asInt()))
                .isEqualTo(List.of(team, posted, notPosted, withoutTasks, off));
    }

    private JsonNode teamToday(String token) {
        Reply reply = api.get(token, "/v1/dashboard/team-today");
        assertThat(reply.status()).isEqualTo(200);
        return reply.json();
    }

    private Reply day(String token, String personId, String query) {
        return api.get(token, "/v1/dashboard/people/" + personId + query);
    }

    private JsonNode personDay(String token, String personId, String query) {
        Reply reply = day(token, personId, query);
        assertThat(reply.status()).isEqualTo(200);
        return reply.json();
    }

    private PersonCopy person(String id, String name, Role role, String managerId) {
        return new PersonCopy(id, org, name, role, managerId, "ACTIVE", 1);
    }

    private void workingDays(List<DayOfWeek> days) {
        mongo.save(new OrganisationCopy(org, "Org", zone.getId(), days, LocalTime.of(9, 30), LocalTime.of(18, 30), LocalTime.of(10, 0), 1));
    }

    private void saveTask(String id, String projectId, String assigneeId, String status) {
        mongo.save(new TaskCopy(id, org, projectId, "Task " + id, assigneeId, status, today, 1));
    }

    private void savePost(String personId, String taskId, String projectId, String status, LocalDate day, String note) {
        mongo.save(new DayPost(DayPost.id(personId, day, taskId), org, personId, day, taskId, projectId, "u-" + UUID.randomUUID(),
                status, note, now, now));
    }

    private void task(String id, String projectId, String assigneeId, String status, int version) {
        events.send(Topics.TASK, id, version == 1 ? "TASK_CREATED" : "TASK_CHANGED", meera,
                new TaskSnapshot(id, projectId, "Task " + id, meera, assigneeId, null, today, status, version));
    }

    private void post(String personId, String taskId, String projectId, String status, LocalDate day, Instant writtenAt, String note) {
        events.send(Topics.THREAD, taskId, "UPDATE_POSTED", personId,
                new ThreadEntry(UUID.randomUUID().toString(), taskId, projectId, status, day, writtenAt, note, List.of()));
    }

    private void daysOff(String type, String id, LocalDate... dates) {
        events.send(Topics.DAY_OFF, id, type, admin, new DaysOff(id, List.of(dates), 1));
    }

    private static void eventually(org.awaitility.core.ThrowingRunnable check) {
        Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).untilAsserted(check);
    }
}
