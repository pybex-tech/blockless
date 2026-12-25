package com.dailyupdates.notification;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import com.dailyupdates.common.clients.SmsSender;
import com.dailyupdates.common.directory.DaysOffCopy;
import com.dailyupdates.common.directory.OrganisationCopy;
import com.dailyupdates.common.directory.PersonCopy;
import com.dailyupdates.common.directory.ProjectCopy;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.events.contract.DaysOff;
import com.dailyupdates.common.events.contract.PersonSnapshot;
import com.dailyupdates.common.events.contract.SessionEnded;
import com.dailyupdates.common.events.contract.TaskSnapshot;
import com.dailyupdates.common.events.contract.ThreadEntry;
import com.dailyupdates.common.security.Role;
import com.dailyupdates.common.test.Api;
import com.dailyupdates.common.test.Api.Reply;
import com.dailyupdates.common.test.TestEvents;
import com.dailyupdates.common.test.TestInfrastructure;
import com.dailyupdates.common.test.TestTokens;
import com.dailyupdates.notification.application.Contacts;
import com.dailyupdates.notification.application.PushSender;
import com.dailyupdates.notification.application.TeamsAlerts;
import com.dailyupdates.notification.domain.Delivery;
import com.dailyupdates.notification.domain.Device;
import com.dailyupdates.notification.domain.TaskCopy;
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
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.adapter.RecordFilterStrategy;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {"app.send-every=100ms", "app.retry-after=100ms", "app.daily-reminder-every=300ms", "app.kafka.retry-for=20s"})
@AutoConfigureMockMvc
@ActiveProfiles("local")
@ContextConfiguration(initializers = TestInfrastructure.class)
@Import({TestTokens.class, NotificationServiceTest.Fakes.class})
class NotificationServiceTest {

    static final Map<String, List<String>> PUSHED = new ConcurrentHashMap<>();
    static final Map<String, List<String>> TEAMS = new ConcurrentHashMap<>();
    static final Map<String, String> SMS = new ConcurrentHashMap<>();
    static final Map<String, Integer> FAILURES_LEFT = new ConcurrentHashMap<>();
    static final Set<String> GONE = ConcurrentHashMap.newKeySet();

    @TestConfiguration
    static class Fakes {
        @Bean
        RecordFilterStrategy<Object, Object> onlyFromThisRun() {
            return TestEvents.onlyFromThisRun();
        }

        @Bean
        @Primary
        PushSender push() {
            return (token, title, body, data) -> {
                if (GONE.contains(token)) {
                    throw new PushSender.UnknownDeviceException();
                }
                failIfAsked(token);
                PUSHED.computeIfAbsent(token, t -> new CopyOnWriteArrayList<>()).add(title + " | " + body);
            };
        }

        @Bean
        @Primary
        SmsSender sms() {
            return (phone, template, variables) -> {
                failIfAsked(phone);
                SMS.put(phone, template + " " + variables.get("name") + " @ " + variables.get("organisation"));
            };
        }

        @Bean
        @Primary
        Contacts contacts() {
            return personId -> Optional.of("+91" + personId);
        }

        @Bean
        @Primary
        TeamsAlerts teams() {
            return (personId, title, body) -> {
                failIfAsked("teams-" + personId);
                TEAMS.computeIfAbsent(personId, id -> new CopyOnWriteArrayList<>()).add(title + " | " + body);
                return !personId.startsWith("neha"); // Neha has no Teams
            };
        }

        private static void failIfAsked(String key) {
            if (FAILURES_LEFT.computeIfPresent(key, (k, left) -> left - 1) instanceof Integer left && left >= 0) {
                throw new IllegalStateException("asked to fail");
            }
        }
    }

    @Autowired MockMvc mvc;
    @Autowired MongoTemplate mongo;
    @Autowired KafkaTemplate<String, String> kafka;

    // A new organisation for each test: Meera manages Rohan and Neha, who are on the project
    final String org = UUID.randomUUID().toString();
    final String meera = "meera-" + org, rohan = "rohan-" + org, neha = "neha-" + org, dev = "dev-" + org, vikram = "vikram-" + org;
    final String asMeera = TestTokens.person(meera, org, Role.MANAGER);
    final String asRohan = TestTokens.person(rohan, org, Role.EMPLOYEE);
    final String asNeha = TestTokens.person(neha, org, Role.EMPLOYEE);
    final String asDev = TestTokens.person(dev, org, Role.MANAGER);
    final String project = "project-" + org, task = "task-" + org;

    // A time zone where it is now about noon, so the tests work at any time of day
    final ZoneId zone = ZoneOffset.ofHours(12 - OffsetDateTime.now(ZoneOffset.UTC).getHour());
    final LocalDate today = LocalDate.now(zone);

    Api api;
    TestEvents events;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
        events = new TestEvents(kafka, org);
        mongo.insertAll(List.of(
                person(meera, "Meera", Role.MANAGER, null), person(rohan, "Rohan", Role.EMPLOYEE, meera), person(neha, "Neha", Role.EMPLOYEE, meera),
                person(dev, "Dev", Role.MANAGER, null), person(vikram, "Vikram", Role.EMPLOYEE, dev),
                new ProjectCopy(project, org, "Warehouse move", meera, "ACTIVE", List.of(rohan, neha), 1),
                organisation(LocalTime.of(23, 59), List.of(DayOfWeek.values()))));
    }

    @Test
    void aNewTaskAlertsTheAssignee() {
        register(asRohan, "rohans-phone");
        task("TASK_CREATED", neha, rohan, null, today, 1);
        eventually(() -> assertThat(alerts(asRohan)).containsExactly("Neha gave you a task | Test scanners"));
        eventually(() -> assertThat(pushed("rohans-phone")).containsExactly("Neha gave you a task | Test scanners"));
        Reply inbox = api.get(asRohan, "/v1/notifications");
        assertThat(inbox.json().path("unreadCount").asInt()).isEqualTo(1);
        assertThat(inbox.json().path("items").get(0).path("task").path("id").asString()).isEqualTo(task);
        assertThat(inbox.json().path("items").get(0).path("project").path("name").asString()).isEqualTo("Warehouse move");
        assertThat(alerts(asNeha)).isEmpty();
    }

    @Test
    void reassigningAlertsBothPeopleAndNewDatesAlertTheAssignee() {
        task("TASK_ASSIGNED", meera, neha, rohan, today, 2);
        eventually(() -> assertThat(alerts(asNeha)).containsExactly("Meera gave you a task | Test scanners"));
        assertThat(alerts(asRohan)).containsExactly("Meera gave your task to Neha | Test scanners");

        task("TASK_DUE_DATE_CHANGED", meera, neha, null, LocalDate.of(2026, 12, 24), 3);
        eventually(() -> assertThat(alerts(asNeha)).first().isEqualTo("Meera changed a due date | Test scanners is now due Thu 24 Dec"));

        task("TASK_CREATED", rohan, rohan, null, today, 4); // giving yourself a task is no news
        task("TASK_CHANGED", meera, neha, null, today, 5);
        task("TASK_DUE_DATE_CHANGED", meera, neha, null, LocalDate.of(2026, 12, 25), 6);
        eventually(() -> assertThat(alerts(asNeha)).hasSize(3));
        assertThat(alerts(asRohan)).hasSize(1);
    }

    @Test
    void updatesReachTheManagerAndThoseOnTheTask() {
        register(asMeera, "meeras-phone");
        saveTask(task, neha, rohan, "PENDING", null);
        entry("UPDATE_POSTED", rohan, "u1", "ON_TRACK", "8 of 12 tested");
        eventually(() -> assertThat(alerts(asMeera)).containsExactly("Rohan posted an update | Test scanners: 8 of 12 tested"));
        assertThat(alerts(asNeha)).hasSize(1); // she created the task
        assertThat(alerts(asRohan)).isEmpty();
        entry("UPDATE_POSTED", rohan, "u2", "BLOCKED", "No label rolls");
        eventually(() -> assertThat(pushed("meeras-phone")).containsExactly("Rohan is blocked | Test scanners: No label rolls"));
    }

    @Test
    void commentsReachEveryoneInTheThreadWhoCanStillSeeIt() {
        saveTask(task, meera, rohan, "PENDING", null);
        entry("COMMENT_ADDED", neha, "c1", null, "Where are the spares?");
        eventually(() -> assertThat(alerts(asRohan)).containsExactly("Neha commented on your task | Where are the spares?"));
        assertThat(alerts(asMeera)).containsExactly("Neha commented on Test scanners | Where are the spares?");
        entry("COMMENT_ADDED", rohan, "c2", null, null);
        eventually(() -> assertThat(alerts(asNeha)).containsExactly("Rohan commented on Test scanners | Sent a file"));

        mongo.save(new ProjectCopy(project, org, "Warehouse move", meera, "ACTIVE", List.of(rohan), 2)); // Neha leaves
        entry("COMMENT_ADDED", rohan, "c3", null, "Found them");
        eventually(() -> assertThat(alerts(asMeera)).hasSize(3));
        assertThat(alerts(asNeha)).hasSize(1);

        entry("COMMENT_DELETED", rohan, "c3", null, null);
        eventually(() -> assertThat(alerts(asMeera)).hasSize(2));
    }

    @Test
    void anEventHandledTwiceAlertsOnce() {
        String eventId = UUID.randomUUID().toString();
        for (int i = 0; i < 2; i++) {
            events.send(Topics.TASK, task, eventId, "TASK_CREATED", Instant.now(), meera, snapshot(rohan, null, today, 1));
        }
        task("TASK_DUE_DATE_CHANGED", meera, rohan, null, today, 2);
        eventually(() -> assertThat(alerts(asRohan)).hasSize(2));
    }

    @Test
    void oldEventsAlertNobody() {
        String kavya = "kavya-" + org;
        Instant lastWeek = Instant.now().minus(Duration.ofDays(7));
        events.send(Topics.TASK, task, UUID.randomUUID().toString(), "TASK_CREATED", lastWeek, meera, snapshot(rohan, null, today, 1));
        events.send(Topics.PERSON, kavya, UUID.randomUUID().toString(), "PERSON_INVITED", lastWeek, meera, invited(kavya, 1));
        eventually(() -> assertThat(mongo.findById(task, TaskCopy.class)).isNotNull());
        eventually(() -> assertThat(mongo.findById(kavya, PersonCopy.class)).isNotNull());
        assertThat(alerts(asRohan)).isEmpty();
        assertThat(deliveries(kavya)).isZero();
        assertThat(SMS).doesNotContainKey("+91" + kavya);
    }

    @Test
    void aCommentThatArrivesBeforeItsTaskWaitsForIt() throws Exception {
        entry("COMMENT_ADDED", neha, "c1", null, "early");
        Thread.sleep(700);
        task("TASK_CREATED", meera, rohan, null, today, 1);
        eventually(() -> assertThat(alerts(asRohan)).contains("Neha commented on your task | early"));
    }

    @Test
    void peopleChooseWhatIsPushed() {
        assertThat(api.get(asRohan, "/v1/notifications/preferences").json().path("tasks").asBoolean()).isTrue();
        assertThat(api.put(asRohan, "/v1/notifications/preferences", null, "{\"tasks\":false}").status()).isEqualTo(400);
        api.put(asRohan, "/v1/notifications/preferences", null, "{\"tasks\":false,\"updates\":true,\"comments\":true,\"reminders\":true}");
        assertThat(api.get(asRohan, "/v1/notifications/preferences").json().path("tasks").asBoolean()).isFalse();
        register(asRohan, "quiet-phone");
        task("TASK_CREATED", meera, rohan, null, today, 1);
        eventually(() -> assertThat(alerts(asRohan)).hasSize(1));
        entry("COMMENT_ADDED", meera, "c1", null, "hi");
        eventually(() -> assertThat(pushed("quiet-phone")).containsExactly("Meera commented on your task | hi"));
    }

    @Test
    void pushStopsWhenSomeoneElseUsesThePhoneSignsOutOrLeaves() {
        register(asRohan, "shared-phone");
        register(asNeha, "shared-phone");
        assertThat(devices(rohan)).isZero();
        assertThat(devices(neha)).isEqualTo(1);

        events.send(Topics.SESSION, neha, "SESSION_ENDED", neha, new SessionEnded("another-session", neha));
        events.send(Topics.SESSION, neha, "SESSION_ENDED", neha, new SessionEnded("session-" + neha, neha));
        eventually(() -> assertThat(devices(neha)).isZero());

        register(asRohan, "rohans-own");
        events.send(Topics.PERSON, rohan, "PERSON_DEACTIVATED", meera, new PersonSnapshot(rohan, "Rohan", "EMPLOYEE", meera, "DEACTIVATED", List.of(), 2));
        eventually(() -> assertThat(devices(rohan)).isZero());

        register(asNeha, "nehas-own");
        assertThat(api.delete(asNeha, "/v1/notifications/devices/nehas-own").status()).isEqualTo(204);
        assertThat(devices(neha)).isZero();
    }

    @Test
    void failedMessagesAreTriedAgainAndDeadPhonesForgotten() {
        register(asRohan, "flaky");
        FAILURES_LEFT.put(token("flaky"), 3);
        task("TASK_CREATED", meera, rohan, null, today, 1);
        eventually(() -> assertThat(pushed("flaky")).hasSize(1));

        GONE.add(token("flaky"));
        task("TASK_DUE_DATE_CHANGED", meera, rohan, null, today.plusDays(1), 2);
        eventually(() -> assertThat(devices(rohan)).isZero());
        eventually(() -> assertThat(deliveries(rohan)).isZero());
    }

    @Test
    void invitesNewPeopleBySms() {
        String kavya = "kavya-" + org, arjun = "arjun-" + org;
        FAILURES_LEFT.put("+91" + kavya, 2);
        events.send(Topics.PERSON, kavya, "PERSON_INVITED", meera, invited(kavya, 1));
        eventually(() -> assertThat(SMS.get("+91" + kavya)).isEqualTo("invitation Kavya Nair @ Pune Field Services and Logist"));

        SMS.remove("+91" + kavya);
        events.send(Topics.PERSON, kavya, "PERSON_INVITED", meera, invited(kavya, 1)); // "invite again" has the same version
        eventually(() -> assertThat(SMS).containsKey("+91" + kavya));

        // Already joined by the time the invitation is handled
        mongo.insert(new PersonCopy(arjun, org, "Arjun", Role.EMPLOYEE, meera, "ACTIVE", 2));
        events.send(Topics.PERSON, arjun, "PERSON_INVITED", meera, new PersonSnapshot(arjun, "Arjun", "EMPLOYEE", meera, "INVITED", List.of(), 1));
        events.send(Topics.PERSON, arjun, "PERSON_CHANGED", meera, new PersonSnapshot(arjun, "Arjun K", "EMPLOYEE", meera, "ACTIVE", List.of(), 3));
        eventually(() -> assertThat(mongo.findById(arjun, PersonCopy.class).version()).isEqualTo(3));
        assertThat(SMS).doesNotContainKey("+91" + arjun);
    }

    @Test
    void managersRemindTheirOwnTeamOncePerHour() {
        saveTask(task, meera, rohan, "ON_TRACK", today.minusDays(1));
        assertThat(remind(asMeera, rohan, neha).text()).isEqualTo("{\"sent\":2,\"skipped\":0}");
        assertThat(alerts(asRohan)).containsExactly("Meera reminded you to post today's update | 1 task has no update yet");
        assertThat(remind(asMeera, rohan).text()).isEqualTo("{\"sent\":0,\"skipped\":1}");
        assertThat(remind(asDev, rohan).code()).isEqualTo("NOT_YOUR_TEAM");
        assertThat(remind(asDev, vikram, rohan).status()).isEqualTo(403);
        assertThat(alerts(TestTokens.person(vikram, org, Role.EMPLOYEE))).isEmpty(); // all or nothing
        assertThat(remind(asRohan, neha).status()).isEqualTo(403);
    }

    @Test
    void theDailyReminderGoesOnceToThoseWithTasksLeft() throws Exception {
        saveTask("a-" + org, meera, rohan, "PENDING", null);
        saveTask("b-" + org, meera, rohan, "BLOCKED", today.minusDays(1));
        saveTask("c-" + org, meera, neha, "ON_TRACK", today); // already updated
        saveTask("d-" + org, meera, neha, "COMPLETED", null);
        mongo.save(organisation(LocalTime.now(zone).minusMinutes(1), List.of(today.getDayOfWeek())));
        eventually(() -> assertThat(alerts(asRohan)).containsExactly("Time for today's update | 2 tasks have no update yet"));
        Thread.sleep(700); // two more rounds
        assertThat(alerts(asRohan)).hasSize(1);
        assertThat(alerts(asNeha)).isEmpty();
    }

    @Test
    void noDailyReminderOnADayOffOrHoursLate() throws Exception {
        saveTask(task, meera, rohan, "PENDING", null);
        mongo.save(organisation(LocalTime.now(zone).minusMinutes(1), List.of(today.getDayOfWeek().plus(1))));
        Thread.sleep(700);
        mongo.remove(Query.query(Criteria.where("_id").is("daily:" + org + ":" + today)), "reminderLogs");
        mongo.save(organisation(LocalTime.now(zone).minusHours(3), List.of(DayOfWeek.values())));
        Thread.sleep(700);
        assertThat(alerts(asRohan)).isEmpty();
    }

    @Test
    void nobodyIsRemindedOnLeaveOrAHoliday() throws Exception {
        saveTask("a-" + org, meera, rohan, "PENDING", null);
        saveTask("b-" + org, meera, neha, "PENDING", null);
        daysOff("PERSON_DAYS_OFF_CHANGED", rohan, today);
        eventually(() -> assertThat(mongo.findById(rohan, DaysOffCopy.class)).isNotNull());
        assertThat(remind(asMeera, rohan, neha).text()).isEqualTo("{\"sent\":1,\"skipped\":1}");
        mongo.save(organisation(LocalTime.now(zone).minusMinutes(1), List.of(DayOfWeek.values())));
        eventually(() -> assertThat(alerts(asNeha)).hasSize(2)); // by Meera and by the daily reminder
        assertThat(alerts(asRohan)).isEmpty();

        daysOff("HOLIDAYS_CHANGED", org, today);
        eventually(() -> assertThat(mongo.findById(org, DaysOffCopy.class)).isNotNull());
        mongo.remove(Query.query(Criteria.where("_id").in("daily:" + org + ":" + today, "daily:" + neha + ":" + today)), "reminderLogs");
        Thread.sleep(700);
        assertThat(alerts(asNeha)).hasSize(2);
    }

    @Test
    void alertsAlsoGoToTeamsForThoseWhoWantIt() {
        String wanted = "{\"tasks\":true,\"updates\":true,\"comments\":false,\"reminders\":true%s}";
        // As saved before Teams existed
        mongo.getCollection("preferences").insertOne(new org.bson.Document(Map.of("_id", rohan, "tasks", true, "updates", true, "comments", true, "reminders", true)));
        assertThat(api.get(asRohan, "/v1/notifications/preferences").json().path("teams").asBoolean(true)).isFalse();
        api.put(asRohan, "/v1/notifications/preferences", null, wanted.formatted(",\"teams\":true"));
        api.put(asRohan, "/v1/notifications/preferences", null, wanted.formatted("")); // an older app doesn't know about it
        assertThat(api.get(asRohan, "/v1/notifications/preferences").json().path("teams").asBoolean()).isTrue();
        api.put(asNeha, "/v1/notifications/preferences", null, wanted.formatted(",\"teams\":true"));

        FAILURES_LEFT.put("teams-" + rohan, 2);
        entry("COMMENT_ADDED", meera, "c0", null, "not wanted");
        task("TASK_ASSIGNED", meera, rohan, neha, today, 1);
        eventually(() -> assertThat(TEAMS.get(rohan)).containsExactly("Meera gave you a task | Test scanners"));
        eventually(() -> assertThat(TEAMS.get(neha)).hasSize(1));
        eventually(() -> assertThat(deliveries(rohan) + deliveries(neha)).isZero()); // not tried again
        assertThat(TEAMS.get(neha)).hasSize(1);
        assertThat(TEAMS).doesNotContainKey(meera);
    }

    @Test
    void theInboxIsPagedAndPrivate() {
        for (int version = 1; version <= 3; version++) {
            task("TASK_DUE_DATE_CHANGED", meera, rohan, null, LocalDate.of(2026, 12, 20 + version), version);
        }
        eventually(() -> assertThat(alerts(asRohan)).hasSize(3));
        Reply first = api.get(asRohan, "/v1/notifications?limit=2");
        Reply second = api.get(asRohan, "/v1/notifications?limit=2&cursor=" + first.get("nextCursor"));
        assertThat(first.json().path("items").get(0).path("body").asString()).endsWith("23 Dec");
        assertThat(second.json().path("items").size()).isEqualTo(1);

        String id = first.json().path("items").get(0).path("id").asString();
        assertThat(api.post(asNeha, "/v1/notifications/" + id + "/read", null).status()).isEqualTo(404);
        assertThat(api.post(asRohan, "/v1/notifications/" + id + "/read", null).status()).isEqualTo(204);
        assertThat(api.post(asRohan, "/v1/notifications/" + id + "/read", null).status()).isEqualTo(204);
        assertThat(api.get(asRohan, "/v1/notifications").json().path("unreadCount").asInt()).isEqualTo(2);
        api.post(asRohan, "/v1/notifications/read-all", null);
        assertThat(api.get(asRohan, "/v1/notifications").json().path("unreadCount").asInt()).isZero();
    }

    // Helpers

    private PersonCopy person(String id, String name, Role role, String managerId) {
        return new PersonCopy(id, org, name, role, managerId, "ACTIVE", 1);
    }

    private PersonSnapshot invited(String id, long version) {
        return new PersonSnapshot(id, "Kavya Nair", "EMPLOYEE", meera, "INVITED", List.of(), version);
    }

    private OrganisationCopy organisation(LocalTime reminderAt, List<DayOfWeek> workingDays) {
        return new OrganisationCopy(org, "Pune Field Services and Logistics", zone.getId(), workingDays, LocalTime.of(9, 30), LocalTime.of(18, 30), reminderAt, 1);
    }

    private void saveTask(String id, String creatorId, String assigneeId, String status, LocalDate lastUpdateDate) {
        mongo.insert(new TaskCopy(id, org, project, "Test scanners", creatorId, assigneeId, status, today, 1, Set.of(), lastUpdateDate));
    }

    private TaskSnapshot snapshot(String assigneeId, String previousAssigneeId, LocalDate due, long version) {
        return new TaskSnapshot(task, project, "Test scanners", meera, assigneeId, previousAssigneeId, due, "PENDING", version);
    }

    private void task(String type, String actorId, String assigneeId, String previousAssigneeId, LocalDate due, long version) {
        events.send(Topics.TASK, task, type, actorId, snapshot(assigneeId, previousAssigneeId, due, version));
    }

    private void entry(String type, String actorId, String entryId, String status, String text) {
        boolean update = type.equals("UPDATE_POSTED");
        events.send(Topics.THREAD, task, type, actorId, new ThreadEntry(entryId + "-" + org, task, project, status, update ? today : null,
                update ? Instant.now() : null, text, List.of()));
    }

    private void daysOff(String type, String id, LocalDate... dates) {
        events.send(Topics.DAY_OFF, id, type, meera, new DaysOff(id, List.of(dates), 1));
    }

    private Reply remind(String token, String... personIds) {
        return api.post(token, "/v1/notifications/reminders", "{\"personIds\":[\"" + String.join("\",\"", personIds) + "\"]}");
    }

    private void register(String token, String phone) {
        assertThat(api.put(token, "/v1/notifications/devices/" + phone, null,
                "{\"token\":\"" + token(phone) + "\",\"platform\":\"ANDROID\"}").status()).isEqualTo(204);
    }

    private String token(String phone) {
        return phone + "-" + org;
    }

    private List<String> pushed(String phone) {
        return PUSHED.getOrDefault(token(phone), List.of());
    }

    private long devices(String personId) {
        return mongo.count(Query.query(Criteria.where("personId").is(personId)), Device.class);
    }

    private long deliveries(String personId) {
        return mongo.count(Query.query(Criteria.where("personId").is(personId)), Delivery.class);
    }

    /** Newest first, as "who did what | details". */
    private List<String> alerts(String token) {
        return api.get(token, "/v1/notifications").json().path("items").valueStream()
                .map(alert -> (alert.path("actor").isNull() ? "" : alert.path("actor").path("name").asString() + " ")
                        + alert.path("title").asString() + " | " + alert.path("body").asString()).toList();
    }

    private static void eventually(org.awaitility.core.ThrowingRunnable check) {
        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(check);
    }
}
