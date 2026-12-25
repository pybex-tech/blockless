package com.dailyupdates.calendar;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;

import com.dailyupdates.calendar.FakeMicrosoft.Company;
import com.dailyupdates.calendar.application.WorkEmails;
import com.dailyupdates.calendar.domain.ConnectAttempt;
import com.dailyupdates.calendar.domain.Connection;
import com.dailyupdates.calendar.domain.PersonDays;
import com.dailyupdates.common.directory.OrganisationCopy;
import com.dailyupdates.common.directory.PersonCopy;
import com.dailyupdates.common.events.OutboxEntry;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.events.contract.PersonSnapshot;
import com.dailyupdates.common.security.Role;
import com.dailyupdates.common.test.Api;
import com.dailyupdates.common.test.Api.Reply;
import com.dailyupdates.common.test.EventContracts;
import com.dailyupdates.common.test.TestEvents;
import com.dailyupdates.common.test.TestInfrastructure;
import com.dailyupdates.common.test.TestTokens;
import org.awaitility.Awaitility;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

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
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.adapter.RecordFilterStrategy;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import static org.assertj.core.api.Assertions.assertThat;

/** Syncs only when a test asks for it, by making one due. */
@SpringBootTest(properties = {"app.check-every=50ms", "app.sync-every=1h", "app.sync-after-change=0s"})
@AutoConfigureMockMvc
@ActiveProfiles("local")
@ContextConfiguration(initializers = TestInfrastructure.class)
@Import({TestTokens.class, CalendarServiceTest.Fakes.class})
@ExtendWith(OutputCaptureExtension.class)
class CalendarServiceTest {

    static final FakeMicrosoft MICROSOFT = new FakeMicrosoft();
    static final Map<String, Map<String, String>> EMAILS = new ConcurrentHashMap<>();
    static final String CALLBACK = "/v1/integrations/microsoft/callback";

    @TestConfiguration
    static class Fakes {
        @Bean
        RecordFilterStrategy<Object, Object> onlyFromThisRun() {
            return TestEvents.onlyFromThisRun();
        }

        @Bean
        @Primary
        WorkEmails workEmails() {
            return organisationId -> EMAILS.getOrDefault(organisationId, Map.of());
        }
    }

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry settings) {
        settings.add("app.microsoft.login-url", MICROSOFT::url);
        settings.add("app.microsoft.graph-url", MICROSOFT::url);
        settings.add("app.microsoft.client-id", () -> FakeMicrosoft.CLIENT);
        settings.add("app.microsoft.client-secret", () -> FakeMicrosoft.SECRET);
        settings.add("app.microsoft.redirect-uri", () -> FakeMicrosoft.CALLBACK);
        settings.add("app.microsoft.teams-app-id", () -> "teams-app");
    }

    @Autowired MockMvc mvc;
    @Autowired MongoTemplate mongo;
    @Autowired KafkaTemplate<String, String> kafka;

    // A new organisation and a new Microsoft company for each test. Work is from 9:30 to 18:30 in India, or 4:00 to 13:00 in UTC
    final String org = UUID.randomUUID().toString(), tenant = UUID.randomUUID().toString();
    final String admin = "admin-" + org, rohan = "rohan-" + org, neha = "neha-" + org;
    final String asAdmin = TestTokens.person(admin, org, Role.ADMIN);
    final String asRohan = TestTokens.person(rohan, org, Role.EMPLOYEE);
    final Company company = new Company();
    final Map<String, String> emails = new ConcurrentHashMap<>();
    final LocalDate day = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).plusDays(3);

    Api api;
    TestEvents events;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
        events = new TestEvents(kafka, org);
        EMAILS.put(org, emails);
        MICROSOFT.companies.put(tenant, company);
        mongo.insertAll(List.of(person(admin, "Sameer", Role.ADMIN), person(rohan, "Rohan", Role.EMPLOYEE), person(neha, "Neha", Role.EMPLOYEE),
                new OrganisationCopy(org, "Pune Field Services", "Asia/Kolkata", List.of(DayOfWeek.values()), LocalTime.of(9, 30), LocalTime.of(18, 30), LocalTime.of(10, 0), 1)));
        // Rohan's mail address differs from the name he signs in with
        company.user("ms-rohan", "rohan@pune.example", "rohan.d@pune.example");
        company.user("ms-neha", null, "neha.o'neil+x@pune.example");
        emails.put(rohan, "rohan@pune.example");
        emails.put(neha, "neha.o'neil+x@pune.example");
    }

    // Holidays

    @Test
    void adminsKeepTheHolidays() {
        LocalDate first = LocalDate.of(day.getYear(), 12, 25), second = LocalDate.of(day.getYear(), 8, 15);
        assertThat(api.put(asAdmin, "/v1/holidays/" + first, null, "{\"name\":\" Christmas \"}").get("name")).isEqualTo("Christmas");
        api.put(asAdmin, "/v1/holidays/" + second, null, "{\"name\":\"Independence\"}");
        api.put(asAdmin, "/v1/holidays/" + second, null, "{\"name\":\"Independence Day\"}");
        JsonNode items = api.get(asRohan, "/v1/holidays?year=" + day.getYear()).json().path("items");
        assertThat(items.size()).isEqualTo(2);
        assertThat(items.get(0).path("date").asString()).isEqualTo(second.toString());
        assertThat(items.get(0).path("name").asString()).isEqualTo("Independence Day");
        assertThat(published(org)).containsExactly(List.of(first.toString()), List.of(second.toString(), first.toString()), List.of(second.toString(), first.toString()));

        api.put(asAdmin, "/v1/holidays/" + second, null, "{\"name\":\"Independence Day\"}"); // nothing new to tell
        assertThat(published(org)).hasSize(3);
        assertThat(api.delete(asAdmin, "/v1/holidays/" + second).status()).isEqualTo(204);
        assertThat(api.delete(asAdmin, "/v1/holidays/" + second).status()).isEqualTo(404);
        assertThat(published(org)).last().isEqualTo(List.of(first.toString()));

        assertThat(api.put(asRohan, "/v1/holidays/" + first, null, "{\"name\":\"x\"}").status()).isEqualTo(403);
        assertThat(api.delete(asRohan, "/v1/holidays/" + first).status()).isEqualTo(403);
        assertThat(api.put(asAdmin, "/v1/holidays/" + first, null, "{\"name\":\" \"}").status()).isEqualTo(400);
        assertThat(api.put(asAdmin, "/v1/holidays/" + first.minusYears(2), null, "{\"name\":\"x\"}").code()).isEqualTo("DATE_OUT_OF_RANGE");
        assertThat(api.put(asAdmin, "/v1/holidays/tomorrow", null, "{\"name\":\"x\"}").status()).isEqualTo(400);
        assertThat(api.get(TestTokens.person("x", "other-organisation", Role.ADMIN), "/v1/holidays?year=" + day.getYear()).json().path("items").size()).isZero();
    }

    // Connecting

    @Test
    void anAdminConnectsTheirCompany() {
        assertThat(api.get(asAdmin, "/v1/integrations/microsoft").json().path("connected").asBoolean()).isFalse();
        Reply started = api.post(asAdmin, "/v1/integrations/microsoft", null);
        assertThat(started.status()).isEqualTo(201);
        String approval = started.get("signInUrl");
        assertThat(approval).startsWith(MICROSOFT.url() + "/organizations/v2.0/adminconsent?");
        Map<String, String> asked = query(approval);
        assertThat(asked).containsEntry("client_id", FakeMicrosoft.CLIENT).containsEntry("redirect_uri", FakeMicrosoft.CALLBACK)
                .containsEntry("scope", "https://graph.microsoft.com/.default");

        String signIn = redirect(CALLBACK + "?admin_consent=True&tenant=" + tenant + "&state=" + asked.get("state"));
        assertThat(signIn).startsWith(MICROSOFT.url() + "/" + tenant + "/oauth2/v2.0/authorize?");
        String code = MICROSOFT.signIn(signIn, FakeMicrosoft.GLOBAL_ADMIN, tenant);
        String backInApp = redirect(CALLBACK + "?code=" + code + "&state=" + asked.get("state"));
        assertThat(backInApp).startsWith("dailyupdates://microsoft?");
        assertThat(query(backInApp)).containsEntry("code", code).containsEntry("state", asked.get("state"));

        Reply connected = finish(asAdmin, asked.get("state"), code);
        assertThat(connected.status()).isEqualTo(200);
        assertThat(connected.json().path("connected").asBoolean()).isTrue();
        assertThat(connected.json().path("connectedBy").path("name").asString()).isEqualTo("Sameer");
        assertThat(mongo.findById(org, Connection.class).tenantId()).isEqualTo(tenant);
        eventually(() -> assertThat(status().path("lastSyncAt").isNull()).isFalse());

        assertThat(finish(asAdmin, asked.get("state"), code).code()).isEqualTo("ALREADY_CONNECTED");
        assertThat(api.post(asAdmin, "/v1/integrations/microsoft", null).code()).isEqualTo("ALREADY_CONNECTED");
    }

    @Test
    void onlyWhoStartedCanFinish() {
        String[] started = startAndSignIn(asAdmin, FakeMicrosoft.GLOBAL_ADMIN, tenant, tenant, FakeMicrosoft.CLIENT);
        // Someone tricks the admin of another organisation into opening their link. It opens that admin's own app
        String victim = TestTokens.person("victim", "victims-organisation", Role.ADMIN);
        assertThat(finish(victim, started[0], started[1]).code()).isEqualTo("MICROSOFT_LINK_EXPIRED");
        assertThat(finish(TestTokens.person("colleague", org, Role.ADMIN), started[0], started[1]).code()).isEqualTo("MICROSOFT_LINK_EXPIRED");
        assertThat(finish(asAdmin, started[0], started[1]).status()).isEqualTo(200);
    }

    @Test
    void theSignInDecidesWhichCompanyItIsNotTheBrowser() {
        // The browser claims to come from a company that approved us, but they signed in to their own
        String own = UUID.randomUUID().toString();
        MICROSOFT.companies.put(own, new Company());
        String[] started = startAndSignIn(asAdmin, FakeMicrosoft.GLOBAL_ADMIN, tenant, own, FakeMicrosoft.CLIENT);
        assertThat(finish(asAdmin, started[0], started[1]).status()).isEqualTo(200);
        assertThat(mongo.findById(org, Connection.class).tenantId()).isEqualTo(own);
    }

    @Test
    void refusesSignInsThatProveTooLittle() {
        String[] started = startAndSignIn(asAdmin, FakeMicrosoft.ORDINARY_USER, tenant, tenant, FakeMicrosoft.CLIENT);
        assertThat(finish(asAdmin, started[0], started[1]).code()).isEqualTo("MICROSOFT_ADMIN_NEEDED");
        started = startAndSignIn(asAdmin, null, tenant, tenant, FakeMicrosoft.CLIENT); // the token says nothing about roles
        assertThat(finish(asAdmin, started[0], started[1]).code()).isEqualTo("MICROSOFT_ADMIN_NEEDED");
        started = startAndSignIn(asAdmin, FakeMicrosoft.GLOBAL_ADMIN, tenant, tenant, "another-app");
        assertThat(finish(asAdmin, started[0], started[1]).code()).isEqualTo("MICROSOFT_SIGN_IN_FAILED");
        started = startAndSignIn(asAdmin, FakeMicrosoft.GLOBAL_ADMIN, tenant, tenant, FakeMicrosoft.CLIENT);
        String[] other = startAndSignIn(asAdmin, FakeMicrosoft.GLOBAL_ADMIN, tenant, tenant, FakeMicrosoft.CLIENT);
        assertThat(finish(asAdmin, started[0], other[1]).code()).isEqualTo("MICROSOFT_SIGN_IN_FAILED"); // the code of another sign-in
        assertThat(finish(asAdmin, started[0], started[1]).code()).isEqualTo("MICROSOFT_LINK_EXPIRED"); // and each works once
        assertThat(mongo.findById(org, Connection.class)).isNull();
    }

    @Test
    void linksExpireAndOddOnesGoBackToTheApp() {
        String state = query(api.post(asAdmin, "/v1/integrations/microsoft", null).get("signInUrl")).get("state");
        assertThat(redirect(CALLBACK + "?error=access_denied&state=" + state)).contains("error=MICROSOFT_DECLINED");
        assertThat(redirect(CALLBACK + "?admin_consent=True&state=" + state + "&tenant=../evil")).startsWith("dailyupdates://").contains("MICROSOFT_LINK_EXPIRED");
        assertThat(redirect(CALLBACK)).startsWith("dailyupdates://");
        assertThat(finish(asAdmin, state, "x").code()).isEqualTo("MICROSOFT_LINK_EXPIRED"); // skipped the approval
        state = query(api.post(asAdmin, "/v1/integrations/microsoft", null).get("signInUrl")).get("state");
        mongo.updateMulti(Query.query(Criteria.where("organisationId").is(org)), Update.update("expiresAt", Instant.now().minusSeconds(1)), ConnectAttempt.class);
        assertThat(redirect(CALLBACK + "?admin_consent=True&tenant=" + tenant + "&state=" + state)).contains("MICROSOFT_LINK_EXPIRED");
        assertThat(mongo.findOne(Query.query(Criteria.where("organisationId").is(org)), Document.class, "connectAttempts") == null
                || !mongo.find(new Query(), Document.class, "connectAttempts").toString().contains(state)).isTrue(); // only its hash is stored
    }

    @Test
    void aCompanyBelongsToOneOrganisationAndOnlyAdminsConnect() {
        connect();
        String otherOrg = UUID.randomUUID().toString(), other = TestTokens.person("o-" + otherOrg, otherOrg, Role.ADMIN);
        String[] started = startAndSignIn(other, FakeMicrosoft.GLOBAL_ADMIN, tenant, tenant, FakeMicrosoft.CLIENT);
        assertThat(finish(other, started[0], started[1]).code()).isEqualTo("MICROSOFT_ALREADY_USED");
        String manager = TestTokens.person("m", org, Role.MANAGER);
        assertThat(api.get(manager, "/v1/integrations/microsoft").status()).isEqualTo(403);
        assertThat(api.post(manager, "/v1/integrations/microsoft", null).status()).isEqualTo(403);
        assertThat(api.delete(manager, "/v1/integrations/microsoft").status()).isEqualTo(403);
        assertThat(finish(manager, "s", "c").status()).isEqualTo(403);
        assertThat(api.get(null, "/v1/integrations/microsoft").status()).isEqualTo(401);
    }

    // Leave

    @Test
    void readsLeaveFromOutlookAndShifts(CapturedOutput output) {
        company.outlook("rohan@pune.example", "oof", day.minusDays(1) + "T18:30", day.plusDays(1) + "T18:30"); // two whole days in India
        company.outlook("rohan@pune.example", "busy", day.plusDays(3) + "T00:00", day.plusDays(4) + "T00:00");
        company.outlook("neha.o'neil+x@pune.example", "oof", day + "T04:00", day + "T08:00"); // the morning...
        company.teams.addAll(List.of("team-1", "team-2", "team-3"));
        company.shifts.put("team-2", List.of(timeOff("ms-neha", day + "T08:00:00Z", day + "T13:00:00Z"), // ...and the rest of the day
                draft("ms-neha"), timeOff("someone-else", day + "T00:00:00Z", day.plusDays(1) + "T00:00:00Z"),
                timeOff("ms-neha", day.minusDays(100) + "T00:00:00Z", day.minusDays(90) + "T00:00:00Z")));
        connect();
        assertThat(dates(rohan)).containsExactly(day, day.plusDays(1));
        assertThat(dates(neha)).containsExactly(day);
        assertThat(published(rohan)).containsExactly(List.of(day.toString(), day.plusDays(1).toString()));

        JsonNode status = status();
        assertThat(status.path("outlook").asString()).isEqualTo("WORKING");
        assertThat(status.path("shifts").asString()).isEqualTo("WORKING");
        assertThat(status.path("peopleFound").asInt()).isEqualTo(2);
        assertThat(status.path("peopleWithoutWorkEmail").asInt()).isEqualTo(1); // the admin
        assertThat(status.path("problem").isNull()).isTrue();

        company.requests.clear();
        sync();
        assertThat(published(rohan)).hasSize(1); // nothing changed, so nothing is said
        assertThat(company.requests).noneMatch(request -> request.contains("team-1") || request.endsWith("/teams")); // only teams with a schedule

        company.calendars.clear();
        sync();
        assertThat(dates(rohan)).isEmpty();
        assertThat(published(rohan)).last().isEqualTo(List.of());
        assertThat(dates(neha)).isEmpty(); // half a day is a working day

        String stored = mongo.getCollectionNames().stream().map(name -> mongo.findAll(Document.class, name).toString()).reduce("", String::concat);
        assertThat(stored).doesNotContain("Secret operation").doesNotContain("rohan@pune.example");
        assertThat(output.getAll()).doesNotContain("Secret operation").doesNotContain("@pune.example").doesNotContain("token-for-");
    }

    @Test
    void worksWithOnlyOneOfTheTwo() {
        company.outlook("rohan@pune.example", "oof", day + "T00:00", day.plusDays(1) + "T00:00");
        company.fail("/teams", 403, 1000);
        connect();
        assertThat(dates(rohan)).containsExactly(day);
        assertThat(status().path("shifts").asString()).isEqualTo("NOT_ALLOWED");
        assertThat(status().path("problem").isNull()).isTrue();

        company.failures.clear();
        company.fail("/getSchedule", 403, 1000);
        company.teams.add("team");
        company.shifts.put("team", List.of(timeOff("ms-neha", day + "T00:00:00Z", day.plusDays(1) + "T00:00:00Z")));
        sync();
        assertThat(status().path("outlook").asString()).isEqualTo("NOT_ALLOWED");
        assertThat(status().path("shifts").asString()).isEqualTo("WORKING");
        assertThat(dates(neha)).containsExactly(day);
        assertThat(dates(rohan)).isEmpty();
    }

    @Test
    void findsAMailboxAndCopesWithManyPeople() {
        IntStream.range(0, 45).forEach(i -> {
            company.user("ms-" + i, "p" + i + "@pune.example", "p" + i + "@pune.example");
            emails.put("p" + i + "-" + org, "p" + i + "@pune.example");
            company.outlook("p" + i + "@pune.example", "oof", day + "T00:00", day.plusDays(1) + "T00:00");
            if (i > 2) {
                company.withoutMailbox.add("ms-" + i);
            }
        });
        emails.put(neha, "nobody@pune.example");
        connect();
        // Few have a mailbox and only some are tried, so it can take more than one sync
        for (int i = 0; i < 10 && !status().path("outlook").asString().equals("WORKING"); i++) {
            sync();
        }
        assertThat(mongo.count(Query.query(Criteria.where("organisationId").is(org).and("dates").is(day)), PersonDays.class)).isEqualTo(45);
        assertThat(status().path("peopleNotFound").get(0).path("name").asString()).isEqualTo("Neha");
        assertThat(status().path("peopleNotFound").size()).isEqualTo(1);
    }

    @Test
    void troubleAtMicrosoftKeepsWhatWeKnow() {
        company.outlook("rohan@pune.example", "oof", day + "T00:00", day.plusDays(1) + "T00:00");
        connect();
        company.calendars.clear();

        company.brokenCalendars.add("rohan@pune.example"); // only his can't be read
        sync();
        assertThat(dates(rohan)).containsExactly(day);
        company.fail("/users", 503, 3);
        syncFails();
        assertThat(status().path("problem").asString()).isEqualTo("NOT_ANSWERING");
        assertThat(dates(rohan)).containsExactly(day);
        company.removedUs = true;
        syncFails();
        assertThat(status().path("problem").asString()).isEqualTo("ACCESS_REMOVED");
        assertThat(dates(rohan)).containsExactly(day);

        company.removedUs = false;
        company.brokenCalendars.clear();
        company.fail("/users", 429, 1); // busy for a moment
        sync();
        assertThat(status().path("problem").isNull()).isTrue();
        assertThat(dates(rohan)).isEmpty();
    }

    @Test
    void disconnectingForgetsEverything() {
        company.outlook("rohan@pune.example", "oof", day + "T00:00", day.plusDays(1) + "T00:00");
        connect();
        assertThat(api.delete(asAdmin, "/v1/integrations/microsoft").status()).isEqualTo(204);
        assertThat(published(rohan)).last().isEqualTo(List.of());
        assertThat(mongo.findById(rohan, PersonDays.class).microsoftId()).isNull();
        assertThat(status().path("connected").asBoolean()).isFalse();
        assertThat(api.delete(asAdmin, "/v1/integrations/microsoft").status()).isEqualTo(404);
        connect(); // and it can be connected again
        assertThat(published(rohan)).last().isEqualTo(List.of(day.toString()));
    }

    @Test
    void aSyncThatIsStillRunningCannotUndoADisconnect() throws Exception {
        connect();
        company.outlook("rohan@pune.example", "oof", day + "T00:00", day.plusDays(1) + "T00:00");
        company.fail("/getSchedule", 429, 1); // makes this sync wait for a second
        company.requests.clear();
        makeDue();
        eventually(() -> assertThat(company.requests).anyMatch(request -> request.endsWith("getSchedule")));
        api.delete(asAdmin, "/v1/integrations/microsoft");
        Thread.sleep(2000);
        assertThat(dates(rohan)).isEmpty();
        assertThat(mongo.findById(org, Connection.class)).isNull();
    }

    @Test
    void newWorkEmailsAreReadSoonAndPeopleWhoLeaveAreForgotten() {
        emails.remove(rohan);
        company.outlook("rohan@pune.example", "oof", day + "T00:00", day.plusDays(1) + "T00:00");
        connect();
        assertThat(dates(rohan)).isEmpty();
        emails.put(rohan, "rohan@pune.example");
        events.send(Topics.PERSON, rohan, "PERSON_CHANGED", admin, new PersonSnapshot(rohan, "Rohan", "EMPLOYEE", null, "ACTIVE", List.of(), 2));
        eventually(() -> assertThat(dates(rohan)).containsExactly(day));

        events.send(Topics.PERSON, rohan, "PERSON_DEACTIVATED", admin, new PersonSnapshot(rohan, "Rohan", "EMPLOYEE", null, "DEACTIVATED", List.of(), 3));
        eventually(() -> assertThat(published(rohan)).last().isEqualTo(List.of()));
        assertThat(mongo.findById(rohan, PersonDays.class).microsoftId()).isNull();
    }

    // Teams

    @Test
    void sendsAlertsToTeams() {
        String alert = "{\"personId\":\"" + rohan + "\",\"title\":\"Neha gave you a task\",\"body\":\"Test scanners\"}";
        String notifications = TestTokens.service("notification-service");
        assertThat(api.post(notifications, "/internal/teams-alerts", alert).status()).isEqualTo(404); // not connected
        connect();
        assertThat(api.post(notifications, "/internal/teams-alerts", alert).status()).isEqualTo(404); // no Teams app
        company.withTeamsApp.add("ms-rohan");
        assertThat(api.post(notifications, "/internal/teams-alerts", alert).status()).isEqualTo(204);
        JsonNode sent = company.alerts.getFirst();
        assertThat(sent.path("activityType").asString()).isEqualTo("systemDefault");
        assertThat(sent.path("templateParameters").get(0).path("value").asString()).isEqualTo("Neha gave you a task");
        assertThat(sent.path("previewText").path("content").asString()).isEqualTo("Test scanners");
        assertThat(sent.path("topic").path("webUrl").asString()).isEqualTo("https://teams.microsoft.com/l/entity/teams-app/home");
        company.fail("/sendActivityNotification", 503, 1);
        assertThat(api.post(notifications, "/internal/teams-alerts", alert).status()).isEqualTo(503);
        assertThat(company.alerts).hasSize(1);
        assertThat(api.post(TestTokens.service("updates-service"), "/internal/teams-alerts", alert).status()).isEqualTo(403);
        assertThat(api.post(asAdmin, "/internal/teams-alerts", alert).status()).isEqualTo(403);
    }

    // Helpers

    private void connect() {
        String[] started = startAndSignIn(asAdmin, FakeMicrosoft.GLOBAL_ADMIN, tenant, tenant, FakeMicrosoft.CLIENT);
        assertThat(finish(asAdmin, started[0], started[1]).status()).isEqualTo(200);
        eventually(() -> assertThat(status().path("lastSyncAt").isNull()).isFalse());
    }

    /** Returns the state and the code. */
    private String[] startAndSignIn(String token, String role, String claimedTenant, String actualTenant, String audience) {
        String state = query(api.post(token, "/v1/integrations/microsoft", null).get("signInUrl")).get("state");
        String signIn = redirect(CALLBACK + "?admin_consent=True&tenant=" + claimedTenant + "&state=" + state);
        return new String[] {state, MICROSOFT.signIn(signIn, role, actualTenant, audience)};
    }

    private Reply finish(String token, String state, String code) {
        return api.post(token, "/v1/integrations/microsoft/finish", "{\"state\":\"" + state + "\",\"code\":\"" + code + "\"}");
    }

    private String redirect(String path) {
        try {
            var response = mvc.perform(MockMvcRequestBuilders.get(java.net.URI.create(path))).andReturn().getResponse();
            assertThat(response.getStatus()).isEqualTo(302);
            return response.getRedirectedUrl();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static Map<String, String> query(String url) {
        return FakeMicrosoft.form(url.substring(url.indexOf('?') + 1));
    }

    private JsonNode status() {
        return api.get(asAdmin, "/v1/integrations/microsoft").json();
    }

    private void makeDue() {
        mongo.updateFirst(Query.query(Criteria.where("_id").is(org)), Update.update("nextSyncAt", Instant.now()), Connection.class);
    }

    private void sync() {
        Instant last = mongo.findById(org, Connection.class).lastSyncAt();
        makeDue();
        eventually(() -> assertThat(mongo.findById(org, Connection.class).lastSyncAt()).isAfter(last));
    }

    private void syncFails() {
        int failures = mongo.findById(org, Connection.class).failures();
        makeDue();
        eventually(() -> assertThat(mongo.findById(org, Connection.class).failures()).isGreaterThan(failures));
    }

    private List<LocalDate> dates(String personId) {
        PersonDays days = mongo.findById(personId, PersonDays.class);
        return days == null ? List.of() : days.dates();
    }

    /** What was published about this person or organisation, oldest first. Also checks it against the contract. */
    private List<List<String>> published(String id) {
        return mongo.find(Query.query(Criteria.where("aggregateid").is(id)).with(Sort.by("_id")), OutboxEntry.class).stream().map(entry -> {
            assertThat(EventContracts.problems(entry.aggregatetype(), entry.payload())).isEmpty();
            return JsonMapper.builder().build().readTree(entry.payload()).path("data").path("dates").valueStream().map(JsonNode::asString).toList();
        }).toList();
    }

    private static Map<String, Object> timeOff(String userId, String start, String end) {
        return Map.of("userId", userId, "sharedTimeOff", Map.of("startDateTime", start, "endDateTime", end, "timeOffReasonId", "TOR_1"));
    }

    private Map<String, Object> draft(String userId) {
        Map<String, Object> item = new HashMap<>(Map.of("userId", userId, "draftTimeOff",
                Map.of("startDateTime", day.plusDays(5) + "T00:00:00Z", "endDateTime", day.plusDays(6) + "T00:00:00Z")));
        item.put("sharedTimeOff", null);
        return item;
    }

    private PersonCopy person(String id, String name, Role role) {
        return new PersonCopy(id, org, name, role, null, "ACTIVE", 1);
    }

    private static void eventually(org.awaitility.core.ThrowingRunnable check) {
        Awaitility.await().atMost(Duration.ofSeconds(15)).pollInterval(Duration.ofMillis(50)).untilAsserted(check);
    }
}
