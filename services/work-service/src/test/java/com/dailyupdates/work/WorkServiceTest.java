package com.dailyupdates.work;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import com.dailyupdates.common.events.OutboxEntry;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.security.Role;
import com.dailyupdates.common.test.Api;
import com.dailyupdates.common.test.Api.Reply;
import com.dailyupdates.common.test.EventContracts;
import com.dailyupdates.common.test.TestInfrastructure;
import com.dailyupdates.common.test.TestTokens;
import com.dailyupdates.work.domain.PersonCopy;
import com.dailyupdates.work.domain.Project;
import com.dailyupdates.work.domain.Task;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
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
@Import(TestTokens.class)
@ContextConfiguration(initializers = TestInfrastructure.class)
class WorkServiceTest {

    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Asia/Kolkata"));

    @Autowired MockMvc mvc;
    @Autowired MongoTemplate mongo;
    @Autowired KafkaTemplate<String, String> kafka;
    @Autowired MeterRegistry metrics;
    @Value("${spring.kafka.bootstrap-servers}") String kafkaServers;

    // A new organisation for each test: Meera manages Rohan and Neha, Dev manages Vikram
    final String org = UUID.randomUUID().toString();
    final String meera = "meera-" + org, rohan = "rohan-" + org, neha = "neha-" + org, dev = "dev-" + org, vikram = "vikram-" + org;
    final String asMeera = TestTokens.person(meera, org, Role.MANAGER);
    final String asRohan = TestTokens.person(rohan, org, Role.EMPLOYEE);
    final String asNeha = TestTokens.person(neha, org, Role.EMPLOYEE);
    final String asDev = TestTokens.person(dev, org, Role.MANAGER);
    final String asVikram = TestTokens.person(vikram, org, Role.EMPLOYEE);
    final String asAdmin = TestTokens.person("admin-" + org, org, Role.ADMIN);

    Api api;
    String projectId;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
        mongo.insertAll(List.of(
                new PersonCopy(meera, org, "Meera", "MANAGER", null, "ACTIVE", 1),
                new PersonCopy(rohan, org, "Rohan", "EMPLOYEE", meera, "ACTIVE", 1),
                new PersonCopy(neha, org, "Neha", "EMPLOYEE", meera, "ACTIVE", 1),
                new PersonCopy(dev, org, "Dev", "MANAGER", null, "ACTIVE", 1),
                new PersonCopy(vikram, org, "Vikram", "EMPLOYEE", dev, "ACTIVE", 1)));
        projectId = createProject(asMeera, meera, rohan, neha).get("id");
    }

    @Test
    void managersCreateProjectsTheyManageWithTheirOwnTeam() {
        assertThat(projectId).isNotBlank();
        assertThat(createProject(asMeera, dev).code()).isEqualTo("CANNOT_CREATE_PROJECT");
        assertThat(createProject(asRohan, rohan).status()).isEqualTo(403);
        assertThat(createProject(asMeera, meera, vikram).code()).isEqualTo("NOT_YOUR_TEAM");
        assertThat(createProject(asAdmin, meera, vikram).status()).isEqualTo(201);
        assertThat(createProject(asAdmin, rohan).code()).isEqualTo("NOT_A_MANAGER");
    }

    @Test
    void projectsAreHiddenFromPeopleNotOnThem() {
        assertThat(api.get(asRohan, "/v1/projects/" + projectId).status()).isEqualTo(200);
        assertThat(api.get(asVikram, "/v1/projects/" + projectId).status()).isEqualTo(404);
        assertThat(api.get(asDev, "/v1/projects/" + projectId).status()).isEqualTo(404);
        assertThat(api.get(asVikram, "/v1/projects").json().path("items").size()).isZero();
        assertThat(api.get(TestTokens.person("x", "another-org", Role.ADMIN), "/v1/projects/" + projectId).status()).isEqualTo(404);

        // Once Dev's team member joins, Dev can see it too, but not edit it
        assertThat(api.put(asAdmin, members(vikram), null, null).status()).isEqualTo(204);
        assertThat(api.get(asDev, "/v1/projects/" + projectId).status()).isEqualTo(200);
        assertThat(api.get(asDev, "/v1/projects").json().path("items").size()).isEqualTo(1);
        assertThat(api.patch(asDev, "/v1/projects/" + projectId, 2, "{\"name\":\"x\"}").code()).isEqualTo("NOT_YOUR_PROJECT");
    }

    @Test
    void anEmployeeCanGiveATaskToAColleagueOnTheSameProject() {
        Reply task = createTask(asRohan, neha);
        assertThat(task.status()).isEqualTo(201);
        assertThat(task.json().path("assignee").path("name").asString()).isEqualTo("Neha");
        assertThat(task.json().path("creator").path("name").asString()).isEqualTo("Rohan");
        assertThat(task.get("status")).isEqualTo("PENDING");

        assertThat(createTask(asRohan, vikram).code()).isEqualTo("ASSIGNEE_NOT_ON_PROJECT");
        assertThat(createTask(asVikram, rohan).status()).isEqualTo(404);
        assertThat(createTask(asRohan, meera).status()).isEqualTo(201); // the project's manager counts too
    }

    @Test
    void anyMemberCanReassign() {
        String id = createTask(asMeera, rohan).get("id");
        Reply moved = api.put(asNeha, "/v1/tasks/" + id + "/assignee", 1, assignee(neha));
        assertThat(moved.json().path("assignee").path("name").asString()).isEqualTo("Neha");
        assertThat(moved.json().path("version").asInt()).isEqualTo(2);
        assertThat(api.put(asNeha, "/v1/tasks/" + id + "/assignee", 1, assignee(rohan)).status()).isEqualTo(412);
        assertThat(api.put(asNeha, "/v1/tasks/" + id + "/assignee", 2, assignee(vikram)).code()).isEqualTo("ASSIGNEE_NOT_ON_PROJECT");
        assertThat(events(id).getLast().payload()).contains("\"TASK_ASSIGNED\"", "\"previousAssigneeId\":\"" + rohan + "\"");

        api.delete(asMeera, "/v1/tasks/" + id);
        assertThat(api.put(asNeha, "/v1/tasks/" + id + "/assignee", 3, assignee(rohan)).code()).isEqualTo("TASK_CLOSED");
    }

    @Test
    void onlyTheCreatorOrAManagerEditsATask() {
        String id = createTask(asRohan, neha).get("id");
        assertThat(api.patch(asNeha, "/v1/tasks/" + id, 1, "{\"name\":\"x\"}").code()).isEqualTo("NOT_YOUR_TASK");
        assertThat(api.delete(asNeha, "/v1/tasks/" + id).status()).isEqualTo(403);
        assertThat(api.patch(asRohan, "/v1/tasks/" + id, 1, "{\"dueDate\":\"" + TODAY.plusDays(3) + "\"}").status()).isEqualTo(200);
        assertThat(api.patch(asRohan, "/v1/tasks/" + id, 2, "{\"dueDate\":\"" + TODAY.minusDays(1) + "\"}").code()).isEqualTo("DUE_DATE_PAST");
        assertThat(api.patch(asMeera, "/v1/tasks/" + id, 2, "{\"name\":\"Renamed\"}").get("name")).isEqualTo("Renamed");
        assertThat(events(id)).extracting(OutboxEntry::type).containsExactly("TASK_CREATED", "TASK_DUE_DATE_CHANGED", "TASK_CHANGED");
    }

    @Test
    void aPostedUpdateChangesTheTaskAndTheCounts() {
        String id = createTask(asMeera, rohan).get("id");
        createTask(asMeera, rohan);
        assertThat(summary(asRohan)).isEqualTo("2 total, 2 to update");

        String eventId = UUID.randomUUID().toString();
        Instant writtenAt = Instant.now();
        post(eventId, id, "COMPLETED", TODAY, writtenAt);
        post(eventId, id, "COMPLETED", TODAY, writtenAt); // Kafka may deliver twice
        post(UUID.randomUUID().toString(), id, "BLOCKED", TODAY.minusDays(1), writtenAt.minusSeconds(90_000)); // arrives late
        comment(id, "COMMENT_ADDED");
        comment(id, "COMMENT_ADDED");
        comment(id, "COMMENT_DELETED");
        String marker = createTask(asMeera, neha).get("id");
        comment(marker, "COMMENT_ADDED");

        Awaitility.await().untilAsserted(() -> {
            Task task = mongo.findById(id, Task.class);
            assertThat(task.status()).isEqualTo(Task.Status.COMPLETED);
            assertThat(task.commentCount()).isEqualTo(1);
            assertThat(task.version()).isEqualTo(2);
        });
        assertThat(summary(asRohan)).isEqualTo("2 total, 1 to update");
        Reply projects = api.get(asRohan, "/v1/projects");
        assertThat(projects.json().path("items").get(0).path("openTasks").asInt()).isEqualTo(2);
        assertThat(projects.json().path("items").get(0).path("myOpenTasks").asInt()).isEqualTo(1);
        assertThat(projects.json().path("items").get(0).path("updatesToday").asInt()).isEqualTo(1);
    }

    @Test
    void statusCannotBeEditedDirectly() {
        String id = createTask(asRohan, rohan).get("id");
        api.patch(asRohan, "/v1/tasks/" + id, 1, "{\"name\":\"n\",\"status\":\"COMPLETED\"}");
        assertThat(api.get(asRohan, "/v1/tasks/" + id).get("status")).isEqualTo("PENDING");
    }

    @Test
    void newPeopleJoinTheirStartingProjectsOnlyOnce() {
        String kavya = "kavya-" + org;
        person(kavya, 1, "INVITED");
        Awaitility.await().untilAsserted(() -> assertThat(mongo.findById(projectId, Project.class).hasMember(kavya)).isTrue());

        assertThat(api.delete(asMeera, members(kavya)).status()).isEqualTo(204);
        person(kavya, 2, "ACTIVE");
        Awaitility.await().untilAsserted(() -> assertThat(mongo.findById(kavya, PersonCopy.class).status()).isEqualTo("ACTIVE"));
        assertThat(mongo.findById(projectId, Project.class).hasMember(kavya)).isFalse();
    }

    @Test
    void membersWithOpenTasksCannotBeRemoved() {
        String id = createTask(asMeera, rohan).get("id");
        assertThat(api.delete(asMeera, members(rohan)).code()).isEqualTo("HAS_OPEN_TASKS");
        api.put(asMeera, "/v1/tasks/" + id + "/assignee", 1, assignee(neha));
        assertThat(api.delete(asMeera, members(rohan)).status()).isEqualTo(204);
        assertThat(api.get(asRohan, "/v1/tasks/" + id).status()).isEqualTo(404);
        assertThat(api.delete(asRohan, members(neha)).status()).isEqualTo(404);
    }

    @Test
    void archivedProjectsTakeNoNewTasks() {
        assertThat(api.patch(asMeera, "/v1/projects/" + projectId, 1, "{\"status\":\"ARCHIVED\"}").get("status")).isEqualTo("ARCHIVED");
        assertThat(createTask(asRohan, rohan).code()).isEqualTo("PROJECT_ARCHIVED");
        assertThat(events(projectId).getLast().type()).isEqualTo("PROJECT_ARCHIVED");
        assertThat(api.get(asRohan, "/v1/projects").json().path("items").size()).isZero();
        assertThat(api.get(asRohan, "/v1/projects?status=ARCHIVED").json().path("items").size()).isEqualTo(1);
    }

    @Test
    void taskListsArePagedByDueDate() {
        for (int day = 5; day > 0; day--) {
            createTask(asMeera, rohan, TODAY.plusDays(day));
        }
        Reply first = api.get(asRohan, "/v1/tasks?assigneeId=me&limit=3");
        Reply second = api.get(asRohan, "/v1/tasks?assigneeId=me&limit=3&cursor=" + first.get("nextCursor"));
        assertThat(dueDates(first)).containsExactly(TODAY.plusDays(1).toString(), TODAY.plusDays(2).toString(), TODAY.plusDays(3).toString());
        assertThat(dueDates(second)).containsExactly(TODAY.plusDays(4).toString(), TODAY.plusDays(5).toString());
        assertThat(dueDates(api.get(asRohan, "/v1/tasks?dueBefore=" + TODAY.plusDays(2)))).hasSize(1);
        assertThat(api.get(asVikram, "/v1/tasks?assigneeId=" + rohan).json().path("items").size()).isZero();
    }

    @Test
    void parksBrokenEventsAndCarriesOn() {
        double before = metrics.get("events.parked").counter().count();
        kafka.send(Topics.PERSON, "broken-" + org, "this is not JSON " + org);
        person("after-" + org, 1, "ACTIVE");
        Awaitility.await().untilAsserted(() -> assertThat(mongo.findById("after-" + org, PersonCopy.class)).isNotNull());
        try (var consumer = new KafkaConsumer<>(java.util.Map.<String, Object>of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafkaServers, ConsumerConfig.GROUP_ID_CONFIG, "dlt-" + org,
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"), new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of("work.people.person.v1.dlt"));
            Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).until(() -> {
                for (var message : consumer.poll(java.time.Duration.ofMillis(300))) {
                    if (message.value().endsWith(org)) {
                        return true;
                    }
                }
                return false;
            });
        }
        assertThat(metrics.get("events.parked").counter().count()).isGreaterThan(before);
        assertThat(metrics.get("events.delay").timer().count()).isPositive();
    }

    @Test
    void everyEventMatchesItsContract() {
        String id = createTask(asRohan, neha).get("id");
        api.put(asRohan, "/v1/tasks/" + id + "/assignee", 1, assignee(rohan));
        assertThat(mongo.findAll(OutboxEntry.class)).isNotEmpty().allSatisfy(event ->
                assertThat(EventContracts.problems(event.aggregatetype(), event.payload())).as(event.payload()).isEmpty());
    }

    // Helpers

    private Reply createProject(String token, String managerId, String... memberIds) {
        return api.post(token, "/v1/projects", """
                {"name":"Warehouse move","description":"d","managerId":"%s","memberIds":[%s]}"""
                .formatted(managerId, String.join(",", java.util.Arrays.stream(memberIds).map(id -> "\"" + id + "\"").toList())));
    }

    private Reply createTask(String token, String assigneeId) {
        return createTask(token, assigneeId, TODAY);
    }

    private Reply createTask(String token, String assigneeId, LocalDate due) {
        return api.post(token, "/v1/tasks", """
                {"projectId":"%s","name":"Test scanners","assigneeId":"%s","dueDate":"%s"}""".formatted(projectId, assigneeId, due));
    }

    private String members(String personId) {
        return "/v1/projects/" + projectId + "/members/" + personId;
    }

    private static String assignee(String personId) {
        return "{\"assigneeId\":\"" + personId + "\"}";
    }

    private String summary(String token) {
        var summary = api.get(token, "/v1/tasks?assigneeId=me").json().path("summary");
        return summary.path("total").asInt() + " total, " + summary.path("needUpdateToday").asInt() + " to update";
    }

    private static List<String> dueDates(Reply reply) {
        return reply.json().path("items").findValuesAsString("dueDate");
    }

    private List<OutboxEntry> events(String id) {
        return mongo.find(Query.query(Criteria.where("aggregateid").is(id))
                .with(Sort.by("_id")), OutboxEntry.class);
    }

    private void post(String eventId, String taskId, String status, LocalDate workDate, Instant writtenAt) {
        send(Topics.THREAD, taskId, eventId, "UPDATE_POSTED", """
                {"entryId":"u1","taskId":"%s","projectId":"%s","status":"%s","workDate":"%s","writtenAt":"%s"}"""
                .formatted(taskId, projectId, status, workDate, writtenAt));
    }

    private void comment(String taskId, String type) {
        send(Topics.THREAD, taskId, UUID.randomUUID().toString(), type,
                "{\"entryId\":\"c1\",\"taskId\":\"%s\",\"projectId\":\"%s\"}".formatted(taskId, projectId));
    }

    private void person(String id, int version, String status) {
        send(Topics.PERSON, id, UUID.randomUUID().toString(), "PERSON_CHANGED", """
                {"id":"%s","name":"Kavya","role":"EMPLOYEE","managerId":"%s","status":"%s","startingProjectIds":["%s"],"version":%d}"""
                .formatted(id, meera, status, projectId, version));
    }

    private void send(String topic, String key, String eventId, String type, String data) {
        String event = """
                {"eventId":"%s","type":"%s","occurredAt":"2026-12-24T05:00:00Z","organisationId":"%s","actorId":"%s","data":%s}"""
                .formatted(eventId, type, org, meera, data);
        assertThat(EventContracts.problems(topic, event)).isEmpty();
        kafka.send(topic, key, event);
    }
}
