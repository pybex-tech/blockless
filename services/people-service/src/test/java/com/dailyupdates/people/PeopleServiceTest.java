package com.dailyupdates.people;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import com.dailyupdates.common.events.Outbox;
import com.dailyupdates.common.events.OutboxEntry;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.mongo.MongoTransactions;
import com.dailyupdates.common.security.Role;
import com.dailyupdates.common.test.Api;
import com.dailyupdates.common.test.Api.Reply;
import com.dailyupdates.common.test.EventContracts;
import com.dailyupdates.common.test.TestInfrastructure;
import com.dailyupdates.common.test.TestTokens;
import com.dailyupdates.people.domain.Organisation;
import com.dailyupdates.people.domain.Person;
import com.dailyupdates.people.domain.ProjectCopy;
import org.awaitility.Awaitility;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
@Import(TestTokens.class)
@ContextConfiguration(initializers = TestInfrastructure.class)
class PeopleServiceTest {

    @Autowired MockMvc mvc;
    @Autowired MongoTemplate mongo;
    @Autowired MongoTransactions transactions;
    @Autowired Outbox outbox;
    @Autowired KafkaTemplate<String, String> kafka;

    Api api;
    Person admin;
    String adminToken;
    String managerId;
    String managerToken;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
        admin = mongo.findOne(Query.query(Criteria.where("name").is("Sameer Khanna")), Person.class);
        adminToken = TestTokens.person(admin.id(), admin.organisationId(), Role.ADMIN);
        managerId = add(adminToken, "Meera Joshi", "MANAGER", null).get("id");
        managerToken = TestTokens.person(managerId, admin.organisationId(), Role.MANAGER);
    }

    @Test
    void createsTheFirstOrganisationAndAdmin() {
        assertThat(mongo.count(new Query(), Organisation.class)).isEqualTo(1);
        Reply organisation = api.get(adminToken, "/v1/organisation");
        assertThat(organisation.get("timeZone")).isEqualTo("Asia/Kolkata");
        assertThat(organisation.get("workStartsAt")).startsWith("09:30");
        assertThat(organisation.json().path("workingDays").size()).isEqualTo(5);
    }

    @Test
    void managerAddsAnEmployeeToTheirTeam() {
        Reply added = add(managerToken, "Kavya Nair", "EMPLOYEE", managerId);
        assertThat(added.status()).isEqualTo(201);
        assertThat(added.get("status")).isEqualTo("INVITED");
        assertThat(added.json().path("version").asInt()).isEqualTo(1);

        Reply details = api.get(managerToken, "/v1/people/" + added.get("id"));
        assertThat(details.get("managerName")).isEqualTo("Meera Joshi");
        assertThat(details.get("phone")).startsWith("+91");
    }

    @Test
    void managerCannotCreateManagersOrFillOtherTeams() {
        assertThat(add(managerToken, "A", "MANAGER", managerId).code()).isEqualTo("CANNOT_ADD_PERSON");
        assertThat(add(managerToken, "B", "ADMIN", managerId).status()).isEqualTo(403);
        assertThat(add(managerToken, "C", "EMPLOYEE", admin.id()).status()).isEqualTo(403);
        String employee = TestTokens.person("e1", admin.organisationId(), Role.EMPLOYEE);
        assertThat(add(employee, "D", "EMPLOYEE", managerId).status()).isEqualTo(403);
        assertThat(api.get(employee, "/v1/people").status()).isEqualTo(403);
    }

    @Test
    void managerAddsPeopleOnlyToProjectsTheyManage() {
        mongo.save(new ProjectCopy("mine-" + managerId, admin.organisationId(), managerId, "ACTIVE", List.of(), 1));
        mongo.save(new ProjectCopy("other-" + managerId, admin.organisationId(), "someone", "ACTIVE", List.of(), 1));
        assertThat(addTo("mine-" + managerId).status()).isEqualTo(201);
        assertThat(addTo("other-" + managerId).code()).isEqualTo("NOT_YOUR_PROJECT");
        assertThat(addTo("missing").code()).isEqualTo("UNKNOWN_PROJECT");
    }

    @Test
    void phoneNumbersAreEncryptedUniqueAndNeverPublished() {
        String phone = phone();
        String body = person("Priya Menon", phone, "EMPLOYEE", managerId);
        String id = api.post(adminToken, "/v1/people", body).get("id");
        assertThat(api.post(adminToken, "/v1/people", body).code()).isEqualTo("PHONE_IN_USE");

        String saved = mongo.findById(id, Document.class, "people").toJson();
        assertThat(saved).doesNotContain(phone.substring(1));
        assertThat(events(id)).isNotEmpty().allSatisfy(event -> assertThat(event.payload()).doesNotContain(phone.substring(1)));
    }

    @Test
    void workEmailsAreEncryptedUniqueAndOnlyForTheCalendar() {
        String email = "Priya." + UUID.randomUUID() + "@Pune.example", stored = email.toLowerCase();
        String withEmail = person("Priya Menon", phone(), "EMPLOYEE", managerId).replace("}", ",\"workEmail\":\"" + email + "\"}");
        String id = api.post(adminToken, "/v1/people", withEmail).get("id");
        assertThat(api.get(adminToken, "/v1/people/" + id).get("workEmail")).isEqualTo(stored);
        assertThat(mongo.findById(id, Document.class, "people").toJson()).doesNotContainIgnoringCase(email);

        String other = add(adminToken, "Someone Else", "EMPLOYEE", managerId).get("id");
        String body = "{\"workEmail\":\"" + stored + "\"}";
        assertThat(api.patch(adminToken, "/v1/people/" + other, 1, body).code()).isEqualTo("WORK_EMAIL_IN_USE");
        assertThat(api.patch(adminToken, "/v1/people/" + other, 1, "{\"workEmail\":\"not an email\"}").status()).isEqualTo(400);
        assertThat(api.patch(adminToken, "/v1/people/" + id, 1, "{\"name\":\"Priya M\"}").status()).isEqualTo(200);
        assertThat(api.get(adminToken, "/v1/people/" + id).get("workEmail")).isEqualTo(stored); // kept if left out

        String path = "/internal/people/work-emails?organisationId=" + admin.organisationId();
        assertThat(api.get(TestTokens.service("calendar-service"), path).text()).contains(stored, id);
        assertThat(api.get(TestTokens.service("notification-service"), path).status()).isEqualTo(403);
        assertThat(api.get(adminToken, path).status()).isEqualTo(403);
        assertThat(api.get(TestTokens.service("calendar-service"), path.replace(admin.organisationId(), "another")).text()).isEqualTo("[]");

        assertThat(api.patch(adminToken, "/v1/people/" + id, 2, "{\"workEmail\":\"\"}").status()).isEqualTo(200);
        assertThat(api.get(adminToken, "/v1/people/" + id).json().path("workEmail").isNull()).isTrue();
        assertThat(api.patch(adminToken, "/v1/people/" + other, 1, body).status()).isEqualTo(200); // free again
        assertThat(api.post(adminToken, "/v1/people/" + other + "/deactivate", null).status()).isEqualTo(204);
        assertThat(api.get(TestTokens.service("calendar-service"), path).text()).doesNotContain(stored);
        assertThat(mongo.findById(other, Person.class).workEmailEncrypted()).isNull();
        assertThat(events(id)).hasSize(3).allSatisfy(event -> assertThat(event.payload()).doesNotContainIgnoringCase(email));
    }

    @Test
    void repeatingARequestCreatesOnePerson() throws Exception {
        String key = UUID.randomUUID().toString();
        String body = person("Vikram Patil", phone(), "EMPLOYEE", managerId);
        List<Reply> replies;
        try (var pool = Executors.newFixedThreadPool(6)) {
            List<Callable<Reply>> calls = IntStream.range(0, 6)
                    .<Callable<Reply>>mapToObj(i -> () -> api.postOnce(adminToken, "/v1/people", body, key)).toList();
            replies = pool.invokeAll(calls).stream().map(call -> call.resultNow()).toList();
        }
        assertThat(replies).allSatisfy(reply -> assertThat(reply.status()).isEqualTo(201));
        assertThat(replies.stream().map(reply -> reply.get("id")).distinct()).hasSize(1);
        assertThat(events(replies.getFirst().get("id"))).hasSize(1);

        String different = person("Someone Else", phone(), "EMPLOYEE", managerId);
        assertThat(api.postOnce(adminToken, "/v1/people", different, key).code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(api.postOnce(adminToken, "/v1/people", different, null).code()).isEqualTo("IDEMPOTENCY_KEY_REQUIRED");
    }

    @Test
    void anEventIsSavedOnlyIfTheChangeIs() {
        long before = mongo.count(new Query(), OutboxEntry.class);
        assertThatThrownBy(() -> transactions.run(() -> {
            outbox.publish(Topics.PERSON, "x", "PERSON_CHANGED", "o", "a", java.util.Map.of());
            throw new IllegalStateException("fails after saving the event");
        })).hasMessage("fails after saving the event");
        assertThat(mongo.count(new Query(), OutboxEntry.class)).isEqualTo(before);
        assertThatThrownBy(() -> outbox.publish(Topics.PERSON, "x", "PERSON_CHANGED", "o", "a", java.util.Map.of()))
                .hasMessageContaining("same transaction");
    }

    @Test
    void changesNeedTheLatestVersion() {
        String id = add(adminToken, "Neha Kulkarni", "EMPLOYEE", managerId).get("id");
        String body = "{\"name\":\"Neha K\"}";
        assertThat(api.patch(managerToken, "/v1/people/" + id, 1, body).status()).isEqualTo(403);
        assertThat(api.patch(adminToken, "/v1/people/" + id, null, body).code()).isEqualTo("IF_MATCH_REQUIRED");
        Reply changed = api.patch(adminToken, "/v1/people/" + id, 1, body);
        assertThat(changed.get("name")).isEqualTo("Neha K");
        assertThat(changed.json().path("version").asInt()).isEqualTo(2);
        assertThat(api.patch(adminToken, "/v1/people/" + id, 1, body).status()).isEqualTo(412);
    }

    @Test
    void protectsTeamsAndTheLastAdmin() {
        add(adminToken, "Farhan Shaikh", "EMPLOYEE", managerId);
        assertThat(api.post(adminToken, "/v1/people/" + managerId + "/deactivate", null).code()).isEqualTo("HAS_TEAM");
        assertThat(api.patch(adminToken, "/v1/people/" + managerId, 1, "{\"role\":\"EMPLOYEE\",\"managerId\":\"" + admin.id() + "\"}").code())
                .isEqualTo("HAS_TEAM");
        assertThat(api.post(adminToken, "/v1/people/" + admin.id() + "/deactivate", null).code()).isEqualTo("LAST_ADMIN");
    }

    @Test
    void signInFindsPeopleUntilTheyAreDeactivated() {
        String phone = phone();
        String id = api.post(adminToken, "/v1/people", person("Ananya Iyer", phone, "EMPLOYEE", managerId)).get("id");
        String lookup = "{\"phone\":\"" + phone + "\"}";
        String service = TestTokens.service("identity-service");
        String notification = TestTokens.service("notification-service");

        assertThat(api.post(service, "/internal/people/lookup", lookup).get("id")).isEqualTo(id);
        assertThat(api.post(service, "/internal/people/" + id + "/activate", null).get("name")).isEqualTo("Ananya Iyer");
        assertThat(api.get(adminToken, "/v1/people/" + id).get("status")).isEqualTo("ACTIVE");
        assertThat(api.get(notification, "/internal/people/" + id + "/contact").get("phone")).isEqualTo(phone);
        assertThat(api.get(service, "/internal/people/" + id + "/contact").status()).isEqualTo(403);
        assertThat(api.post(notification, "/internal/people/lookup", lookup).status()).isEqualTo(403);
        assertThat(api.post(adminToken, "/v1/people/" + id + "/invite", null).code()).isEqualTo("ALREADY_JOINED");

        assertThat(api.post(adminToken, "/v1/people/" + id + "/deactivate", null).status()).isEqualTo(204);
        assertThat(api.post(service, "/internal/people/lookup", lookup).status()).isEqualTo(404);
        assertThat(api.post(service, "/internal/people/" + id + "/activate", null).status()).isEqualTo(404);
        assertThat(events(id)).extracting(OutboxEntry::type)
                .containsExactly("PERSON_INVITED", "PERSON_ACTIVATED", "PERSON_DEACTIVATED");
        // The number is free again
        assertThat(api.post(adminToken, "/v1/people", person("New Owner", phone, "EMPLOYEE", managerId)).status()).isEqualTo(201);
    }

    @Test
    void appAndInternalTokensAreNotInterchangeable() {
        assertThat(api.post(adminToken, "/internal/people/lookup", "{\"phone\":\"+915550100001\"}").status()).isEqualTo(403);
        assertThat(api.get(TestTokens.service("identity-service"), "/v1/people/me").status()).isEqualTo(403);
        assertThat(api.get(null, "/v1/people/me").code()).isEqualTo("SIGN_IN_REQUIRED");
        assertThat(api.get(TestTokens.expired(admin.id(), admin.organisationId(), Role.ADMIN), "/v1/people/me").status()).isEqualTo(401);
    }

    @Test
    void otherOrganisationsStayHidden() {
        String outsider = TestTokens.person("x", "another-organisation", Role.ADMIN);
        assertThat(api.get(outsider, "/v1/people/" + managerId).status()).isEqualTo(404);
        assertThat(api.get(outsider, "/v1/people").json().path("items").size()).isZero();
        assertThat(api.patch(outsider, "/v1/people/" + managerId, 1, "{\"name\":\"x\"}").status()).isEqualTo(404);
    }

    @Test
    void listsAreSearchableAndPaged() {
        List.of("Asha One", "Asha Two", "Asha Three", "Bala").forEach(name -> add(managerToken, name, "EMPLOYEE", managerId));
        Reply first = api.get(managerToken, "/v1/people?q=asha&limit=2");
        assertThat(names(first)).containsExactly("Asha One", "Asha Three");
        Reply second = api.get(managerToken, "/v1/people?q=ASHA&limit=2&cursor=" + first.get("nextCursor"));
        assertThat(names(second)).containsExactly("Asha Two");
        assertThat(second.json().path("nextCursor").isNull()).isTrue();
        assertThat(api.get(managerToken, "/v1/people?limit=0").status()).isEqualTo(400);
        assertThat(api.get(managerToken, "/v1/people?cursor=junk").code()).isEqualTo("INVALID_CURSOR");
    }

    @Test
    void validatesOrganisationSettings() {
        int version = api.get(adminToken, "/v1/organisation").json().path("version").asInt();
        assertThat(api.patch(managerToken, "/v1/organisation", version, "{\"name\":\"x\"}").status()).isEqualTo(403);
        assertThat(api.patch(adminToken, "/v1/organisation", version, "{\"timeZone\":\"Mars\"}").code()).isEqualTo("UNKNOWN_TIME_ZONE");
        assertThat(api.patch(adminToken, "/v1/organisation", version, "{\"workEndsAt\":\"08:00\"}").code()).isEqualTo("WORK_HOURS");
        Reply changed = api.patch(adminToken, "/v1/organisation", version, "{\"reminderAt\":\"10:30\"}");
        assertThat(changed.get("reminderAt")).startsWith("10:30");
        assertThat(changed.json().path("version").asInt()).isEqualTo(version + 1);
    }

    @Test
    void reportsWhichFieldsAreWrong() {
        Reply reply = api.post(adminToken, "/v1/people", "{\"name\":\"\",\"phone\":\"12\"}");
        assertThat(reply.status()).isEqualTo(400);
        assertThat(reply.code()).isEqualTo("INVALID_INPUT");
        assertThat(reply.json().path("errors").findValuesAsString("field")).contains("name", "phone", "role");
        assertThat(api.post(adminToken, "/v1/people", "not json").code()).isEqualTo("INVALID_INPUT");
    }

    @Test
    void keepsACopyOfProjectsAndIgnoresOldNews() {
        String id = UUID.randomUUID().toString();
        send(id, 5, "ACTIVE");
        send(id, 4, "ARCHIVED");
        String last = UUID.randomUUID().toString();
        send(last, 1, "ACTIVE");
        Awaitility.await().untilAsserted(() -> assertThat(mongo.findById(last, ProjectCopy.class)).isNotNull());
        Awaitility.await().untilAsserted(() -> assertThat(mongo.findById(id, ProjectCopy.class).version()).isEqualTo(5));
        assertThat(mongo.findById(id, ProjectCopy.class).isActive()).isTrue();
    }

    @Test
    void everyEventMatchesItsContract() {
        String id = add(adminToken, "Contract Check", "EMPLOYEE", managerId).get("id");
        api.patch(adminToken, "/v1/people/" + id, 1, "{\"name\":\"Changed\"}");
        assertThat(mongo.findAll(OutboxEntry.class)).isNotEmpty().allSatisfy(event ->
                assertThat(EventContracts.problems(event.aggregatetype(), event.payload())).as(event.payload()).isEmpty());
    }

    private void send(String projectId, int version, String status) {
        kafka.send(Topics.PROJECT, projectId, """
                {"eventId":"%s","type":"PROJECT_CHANGED","occurredAt":"2026-12-24T05:00:00Z","organisationId":"o","actorId":"a",
                 "data":{"id":"%s","name":"P","managerId":"m","status":"%s","memberIds":[],"version":%d}}"""
                .formatted(UUID.randomUUID(), projectId, status, version));
    }

    private List<OutboxEntry> events(String personId) {
        return mongo.find(Query.query(Criteria.where("aggregateid").is(personId))
                .with(org.springframework.data.domain.Sort.by("_id")), OutboxEntry.class);
    }

    private Reply add(String token, String name, String role, String manager) {
        return api.post(token, "/v1/people", person(name, phone(), role, manager));
    }

    private Reply addTo(String projectId) {
        return api.post(managerToken, "/v1/people", """
                {"name":"P","phone":"%s","role":"EMPLOYEE","managerId":"%s","projectIds":["%s"]}""".formatted(phone(), managerId, projectId));
    }

    private static String person(String name, String phone, String role, String manager) {
        return """
                {"name":"%s","phone":"%s","role":"%s","managerId":%s}"""
                .formatted(name, phone, role, manager == null ? "null" : "\"" + manager + "\"");
    }

    private static List<String> names(Reply reply) {
        return reply.json().path("items").findValuesAsString("name");
    }

    private static String phone() {
        return "+91" + (5_000_000_000L + Math.floorMod(UUID.randomUUID().getMostSignificantBits(), 999_999_999L));
    }
}
