package com.dailyupdates.updates;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import com.dailyupdates.common.directory.PersonCopy;
import com.dailyupdates.common.directory.ProjectCopy;
import com.dailyupdates.common.events.OutboxEntry;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.events.contract.OrganisationSnapshot;
import com.dailyupdates.common.events.contract.PersonSnapshot;
import com.dailyupdates.common.events.contract.ProjectSnapshot;
import com.dailyupdates.common.events.contract.TaskSnapshot;
import com.dailyupdates.common.security.Role;
import com.dailyupdates.common.test.Api;
import com.dailyupdates.common.test.Api.Reply;
import com.dailyupdates.common.test.EventContracts;
import com.dailyupdates.common.test.TestEvents;
import com.dailyupdates.common.test.TestInfrastructure;
import com.dailyupdates.common.test.TestTokens;
import com.dailyupdates.common.web.ApiException;
import com.dailyupdates.updates.application.Files;
import com.dailyupdates.updates.domain.TaskCopy;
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
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
@ContextConfiguration(initializers = TestInfrastructure.class)
@Import({TestTokens.class, UpdatesServiceTest.Fakes.class})
class UpdatesServiceTest {

    static final List<String> CLAIMS = Collections.synchronizedList(new ArrayList<>());

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        Files files() {
            return (me, claimId, projectId, fileIds) -> {
                if (fileIds.contains("not-ready")) {
                    throw ApiException.conflict("FILE_NOT_READY", "x");
                }
                CLAIMS.add(claimId);
            };
        }
    }

    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");

    @Autowired MockMvc mvc;
    @Autowired MongoTemplate mongo;
    @Autowired KafkaTemplate<String, String> kafka;

    // A new organisation for each test: Meera manages Rohan and Neha, who are on the project. Dev manages Vikram, who isn't
    final String org = UUID.randomUUID().toString();
    final String meera = "meera-" + org, rohan = "rohan-" + org, neha = "neha-" + org, dev = "dev-" + org, vikram = "vikram-" + org;
    final String asMeera = TestTokens.person(meera, org, Role.MANAGER);
    final String asRohan = TestTokens.person(rohan, org, Role.EMPLOYEE);
    final String asNeha = TestTokens.person(neha, org, Role.EMPLOYEE);
    final String asDev = TestTokens.person(dev, org, Role.MANAGER);
    final String asVikram = TestTokens.person(vikram, org, Role.EMPLOYEE);
    final String asAdmin = TestTokens.person("admin-" + org, org, Role.ADMIN);
    final String project = "project-" + org, task = "task-" + org, nehasTask = "neha-task-" + org;

    Api api;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
        mongo.insertAll(List.of(
                new PersonCopy(meera, org, "Meera", Role.MANAGER, null, "ACTIVE", 1),
                new PersonCopy(rohan, org, "Rohan", Role.EMPLOYEE, meera, "ACTIVE", 1),
                new PersonCopy(neha, org, "Neha", Role.EMPLOYEE, meera, "ACTIVE", 1),
                new PersonCopy(dev, org, "Dev", Role.MANAGER, null, "ACTIVE", 1),
                new PersonCopy(vikram, org, "Vikram", Role.EMPLOYEE, dev, "ACTIVE", 1),
                new ProjectCopy(project, org, "Warehouse move", meera, "ACTIVE", List.of(rohan, neha), 1),
                new TaskCopy(task, org, project, "Test scanners", rohan, "PENDING", 1),
                new TaskCopy(nehasTask, org, project, "Label racks", neha, "PENDING", 1)));
    }

    @Test
    void theAssigneePostsAnUpdate() {
        Reply update = post(asRohan, task, "ON_TRACK", "8 of 12 scanners tested.");
        assertThat(update.status()).isEqualTo(201);
        assertThat(update.json().path("task").path("name").asString()).isEqualTo("Test scanners");
        assertThat(update.json().path("person").path("name").asString()).isEqualTo("Rohan");
        assertThat(update.get("workDate")).isEqualTo(LocalDate.now(INDIA).toString());
        assertThat(api.get(asRohan, "/v1/updates/" + update.get("id")).json()).isEqualTo(update.json());

        OutboxEntry event = events().getLast();
        assertThat(event.type()).isEqualTo("UPDATE_POSTED");
        assertThat(event.aggregateid()).isEqualTo(task);
        assertThat(event.payload()).contains("8 of 12 scanners tested.", "\"status\":\"ON_TRACK\"");
    }

    @Test
    void nobodyElseCanPostOnTheTask() {
        assertThat(post(asNeha, task, "ON_TRACK", null).code()).isEqualTo("NOT_YOUR_TASK");
        assertThat(post(asMeera, task, "ON_TRACK", null).code()).isEqualTo("NOT_YOUR_TASK");
        assertThat(post(asAdmin, task, "ON_TRACK", null).code()).isEqualTo("NOT_YOUR_TASK");
        assertThat(post(asVikram, task, "ON_TRACK", null).status()).isEqualTo(404);
        assertThat(post(TestTokens.person(rohan, "another-org", Role.EMPLOYEE), task, "ON_TRACK", null).status()).isEqualTo(404);
    }

    @Test
    void checksTheUpdate() {
        assertThat(post(asRohan, task, "BLOCKED", null).code()).isEqualTo("NOTE_REQUIRED");
        assertThat(post(asRohan, task, "BLOCKED", "   ").code()).isEqualTo("NOTE_REQUIRED");
        assertThat(api.post(asRohan, "/v1/updates", "{\"taskId\":\"" + task + "\"}").code()).isEqualTo("INVALID_INPUT");
        assertThat(post(asRohan, task, "CANCELLED", "x").status()).isEqualTo(400);
        mongo.save(new TaskCopy(task, org, project, "Test scanners", rohan, "CANCELLED", 2));
        assertThat(post(asRohan, task, "ON_TRACK", null).code()).isEqualTo("TASK_CLOSED");
        mongo.save(new ProjectCopy(project, org, "Warehouse move", meera, "ARCHIVED", List.of(rohan, neha), 2));
        assertThat(post(asNeha, nehasTask, "ON_TRACK", null).code()).isEqualTo("PROJECT_ARCHIVED");
        assertThat(comment(asNeha, nehasTask, "hi").code()).isEqualTo("PROJECT_ARCHIVED");
        assertThat(api.get(asNeha, "/v1/threads/" + nehasTask).status()).isEqualTo(200);
    }

    @Test
    void offlineUpdatesCountForTheDayTheyWereWritten() {
        Instant yesterday = Instant.now().minus(Duration.ofHours(24));
        assertThat(written(yesterday).get("workDate")).isEqualTo(LocalDate.ofInstant(yesterday, INDIA).toString());
        assertThat(written(Instant.now().minus(Duration.ofHours(49))).code()).isEqualTo("TOO_OLD");
        assertThat(written(Instant.now().plus(Duration.ofHours(1))).code()).isEqualTo("WRITTEN_IN_FUTURE");
        Reply fastClock = written(Instant.now().plusSeconds(60));
        assertThat(fastClock.get("writtenAt")).isEqualTo(fastClock.get("postedAt"));
    }

    @Test
    void repeatingAPostMakesOneUpdate() throws Exception {
        String key = UUID.randomUUID().toString();
        String body = body(task, "ON_TRACK", "once", "[\"f1\"]");
        List<Reply> replies;
        try (var pool = Executors.newFixedThreadPool(5)) {
            replies = pool.invokeAll(IntStream.range(0, 5).<Callable<Reply>>mapToObj(i -> () -> api.postOnce(asRohan, "/v1/updates", body, key)).toList())
                    .stream().map(call -> call.resultNow()).toList();
        }
        assertThat(replies).allSatisfy(reply -> assertThat(reply.status()).isEqualTo(201));
        assertThat(replies.stream().map(reply -> reply.get("id")).distinct()).hasSize(1);
        assertThat(events()).hasSize(1);

        // Still answered the same after the task has moved to someone else
        mongo.save(new TaskCopy(task, org, project, "Test scanners", neha, "PENDING", 2));
        assertThat(api.postOnce(asRohan, "/v1/updates", body, key).status()).isEqualTo(201);
        assertThat(api.postOnce(asRohan, "/v1/updates", body(task, "ON_TRACK", "other", "[]"), key).code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
    }

    @Test
    void filesAreAttachedWithTheUpdate() {
        Reply update = api.post(asRohan, "/v1/updates", body(task, "ON_TRACK", null, "[\"f1\",\"f2\",\"f1\"]"));
        assertThat(update.json().path("fileIds").size()).isEqualTo(2);
        assertThat(CLAIMS).anyMatch(claim -> claim.startsWith(rohan));
        assertThat(api.post(asRohan, "/v1/updates", body(task, "ON_TRACK", null, "[\"not-ready\"]")).code()).isEqualTo("FILE_NOT_READY");
        assertThat(events()).hasSize(1);

        int before = CLAIMS.size();
        api.post(asNeha, "/v1/updates", body(task, "ON_TRACK", null, "[\"f3\"]")); // refused, so nothing is claimed
        assertThat(CLAIMS).hasSize(before);
    }

    @Test
    void managersSeeTheirTeamsFeedAndEmployeesTheirOwnUpdates() {
        post(asRohan, task, "ON_TRACK", "one");
        post(asRohan, task, "BLOCKED", "two");
        post(asNeha, nehasTask, "COMPLETED", "three");

        assertThat(notes(api.get(asMeera, "/v1/updates"))).containsExactly("three", "two", "one");
        assertThat(notes(api.get(asMeera, "/v1/updates?status=BLOCKED"))).containsExactly("two");
        assertThat(notes(api.get(asMeera, "/v1/updates?personId=" + neha))).containsExactly("three");
        assertThat(notes(api.get(asMeera, "/v1/updates?date=" + LocalDate.now(INDIA)))).hasSize(3);
        assertThat(notes(api.get(asMeera, "/v1/updates?date=" + LocalDate.now(INDIA).minusDays(1)))).isEmpty();
        assertThat(notes(api.get(asMeera, "/v1/updates?projectId=other"))).isEmpty();
        assertThat(notes(api.get(asAdmin, "/v1/updates"))).hasSize(3);
        assertThat(notes(api.get(asDev, "/v1/updates"))).isEmpty();
        assertThat(api.get(asDev, "/v1/updates?personId=" + rohan).code()).isEqualTo("NOT_YOUR_TEAM");

        assertThat(notes(api.get(asRohan, "/v1/updates?personId=me"))).containsExactly("two", "one");
        assertThat(api.get(asRohan, "/v1/updates").status()).isEqualTo(403);
        assertThat(api.get(asRohan, "/v1/updates?personId=" + neha).status()).isEqualTo(403);

        Reply first = api.get(asMeera, "/v1/updates?limit=2");
        Reply second = api.get(asMeera, "/v1/updates?limit=2&cursor=" + first.get("nextCursor"));
        assertThat(notes(first)).containsExactly("three", "two");
        assertThat(notes(second)).containsExactly("one");
        assertThat(second.json().path("nextCursor").isNull()).isTrue();
    }

    @Test
    void updatesAreHiddenFromPeopleNotOnTheProject() {
        String id = post(asRohan, task, "ON_TRACK", "one").get("id");
        assertThat(api.get(asNeha, "/v1/updates/" + id).status()).isEqualTo(200);
        assertThat(api.get(asVikram, "/v1/updates/" + id).status()).isEqualTo(404);
        assertThat(api.get(asDev, "/v1/updates/" + id).status()).isEqualTo(404);
        assertThat(api.get(TestTokens.person("x", "another-org", Role.ADMIN), "/v1/updates/" + id).status()).isEqualTo(404);
    }

    @Test
    void theThreadShowsUpdatesAndCommentsInOrder() {
        post(asRohan, task, "ON_TRACK", "8 of 12 tested");
        assertThat(comment(asMeera, task, "Keep those two aside").status()).isEqualTo(201);
        comment(asNeha, task, "Will do");
        assertThat(comment(asVikram, task, "hello").status()).isEqualTo(404);
        assertThat(comment(asNeha, task, " ").code()).isEqualTo("COMMENT_EMPTY");

        Reply thread = api.get(asRohan, "/v1/threads/" + task + "?limit=2");
        assertThat(texts(thread)).containsExactly("8 of 12 tested", "Keep those two aside");
        assertThat(thread.json().path("items").get(0).path("kind").asString()).isEqualTo("UPDATE");
        assertThat(thread.json().path("items").get(1).path("person").path("role").asString()).isEqualTo("MANAGER");
        assertThat(texts(api.get(asRohan, "/v1/threads/" + task + "?limit=2&cursor=" + thread.get("nextCursor")))).containsExactly("Will do");
        assertThat(api.get(asVikram, "/v1/threads/" + task).status()).isEqualTo(404);
    }

    @Test
    void onlyTheAuthorOrAnAdminDeletesAComment() {
        String mine = comment(asNeha, task, "oops").get("id"), other = comment(asNeha, task, "secret").get("id");
        String update = post(asRohan, task, "ON_TRACK", "x").get("id");
        String path = "/v1/threads/" + task + "/comments/";
        assertThat(api.delete(asRohan, path + mine).code()).isEqualTo("NOT_YOUR_COMMENT");
        assertThat(api.delete(asMeera, path + mine).status()).isEqualTo(403);
        assertThat(api.delete(asNeha, path + mine).status()).isEqualTo(204);
        assertThat(api.delete(asNeha, path + mine).status()).isEqualTo(404);
        assertThat(api.delete(asAdmin, path + other).status()).isEqualTo(204);
        assertThat(api.delete(asRohan, path + update).status()).isEqualTo(404);
        assertThat(events().getLast().type()).isEqualTo("COMMENT_DELETED");
        assertThat(events().getLast().payload()).doesNotContain("secret");
        assertThat(texts(api.get(asRohan, "/v1/threads/" + task))).containsExactly("x");
    }

    @Test
    void learnsAboutPeopleProjectsAndTasksFromKafka() {
        var events = new TestEvents(kafka, org);
        String kavya = "kavya-" + org, newTask = "new-" + org;
        events.send(Topics.PERSON, kavya, "PERSON_INVITED", meera, new PersonSnapshot(kavya, "Kavya", "EMPLOYEE", meera, "INVITED", List.of(), 1));
        events.send(Topics.PROJECT, project, "MEMBERS_CHANGED", meera, new ProjectSnapshot(project, "Warehouse move", meera, "ACTIVE", List.of(rohan, neha, kavya), 2));
        events.send(Topics.PROJECT, project, "MEMBERS_CHANGED", meera, new ProjectSnapshot(project, "Old name", meera, "ACTIVE", List.of(), 1)); // arrives late
        events.send(Topics.TASK, newTask, "TASK_CREATED", meera, new TaskSnapshot(newTask, project, "Unpack", meera, kavya, null, LocalDate.now(INDIA), "PENDING", 1));
        // Kiritimati is 8.5 hours ahead of India, so for part of the day its date is different
        events.send(Topics.ORGANISATION, org, "ORGANISATION_CHANGED", meera, new OrganisationSnapshot(org, "Org", "Pacific/Kiritimati",
                List.of(java.time.DayOfWeek.MONDAY), java.time.LocalTime.of(9, 30), java.time.LocalTime.of(18, 30), java.time.LocalTime.of(10, 0), 1));

        String asKavya = TestTokens.person(kavya, org, Role.EMPLOYEE);
        Awaitility.await().untilAsserted(() -> assertThat(api.get(asKavya, "/v1/threads/" + newTask).status()).isEqualTo(200));
        Awaitility.await().untilAsserted(() -> assertThat(mongo.findById(org, com.dailyupdates.common.directory.OrganisationCopy.class)).isNotNull());
        Reply update = post(asKavya, newTask, "COMPLETED", null);
        assertThat(update.get("workDate")).isEqualTo(LocalDate.now(ZoneId.of("Pacific/Kiritimati")).toString());
        assertThat(update.json().path("project").path("name").asString()).isEqualTo("Warehouse move");
    }

    @Test
    void everyEventMatchesItsContract() {
        post(asRohan, task, "BLOCKED", "x");
        String comment = api.post(asRohan, "/v1/threads/" + task + "/comments", "{\"fileIds\":[\"f1\"]}").get("id");
        api.delete(asRohan, "/v1/threads/" + task + "/comments/" + comment);
        assertThat(events()).hasSize(3).allSatisfy(event ->
                assertThat(EventContracts.problems(event.aggregatetype(), event.payload())).as(event.payload()).isEmpty());
    }

    // Helpers

    private Reply post(String token, String taskId, String status, String note) {
        return api.post(token, "/v1/updates", body(taskId, status, note, "[]"));
    }

    private static String body(String taskId, String status, String note, String fileIds) {
        return "{\"taskId\":\"%s\",\"status\":\"%s\",\"note\":%s,\"fileIds\":%s}"
                .formatted(taskId, status, note == null ? null : "\"" + note + "\"", fileIds);
    }

    private Reply written(Instant writtenAt) {
        return api.post(asRohan, "/v1/updates", "{\"taskId\":\"%s\",\"status\":\"ON_TRACK\",\"writtenAt\":\"%s\"}".formatted(task, writtenAt));
    }

    private Reply comment(String token, String taskId, String text) {
        return api.post(token, "/v1/threads/" + taskId + "/comments", "{\"text\":\"" + text + "\"}");
    }

    private static List<String> notes(Reply reply) {
        assertThat(reply.status()).isEqualTo(200);
        return reply.json().path("items").findValuesAsString("note");
    }

    private static List<String> texts(Reply reply) {
        return reply.json().path("items").findValuesAsString("text");
    }

    private List<OutboxEntry> events() {
        return mongo.find(Query.query(Criteria.where("aggregateid").in(task, nehasTask)).with(Sort.by("_id")), OutboxEntry.class);
    }
}
