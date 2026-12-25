package com.dailyupdates.media;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import com.dailyupdates.common.directory.PersonCopy;
import com.dailyupdates.common.directory.ProjectCopy;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.events.contract.ThreadEntry;
import com.dailyupdates.common.security.Role;
import com.dailyupdates.common.test.Api;
import com.dailyupdates.common.test.Api.Reply;
import com.dailyupdates.common.test.TestEvents;
import com.dailyupdates.common.test.TestInfrastructure;
import com.dailyupdates.common.test.TestTokens;
import com.dailyupdates.media.application.Storage;
import com.dailyupdates.media.application.VirusScanner;
import com.dailyupdates.media.domain.StoredFile;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

/** Uploads and downloads go through real S3-compatible storage. To use one that is already running, set TEST_S3_ENDPOINT. */
@SpringBootTest(properties = "app.clean-up-every=300ms")
@AutoConfigureMockMvc
@ActiveProfiles("local")
@Import(TestTokens.class)
@ContextConfiguration(initializers = TestInfrastructure.class)
class MediaServiceTest {

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry settings) {
        String endpoint = System.getenv("TEST_S3_ENDPOINT");
        if (endpoint == null) {
            var s3 = new GenericContainer<>("chrislusf/seaweedfs:4.59").withCommand("server", "-s3")
                    .withEnv("AWS_ACCESS_KEY_ID", "local-only").withEnv("AWS_SECRET_ACCESS_KEY", "local-only-storage-secret")
                    .withExposedPorts(8333).waitingFor(Wait.forHttp("/healthz").forPort(8333));
            s3.start();
            endpoint = "http://" + s3.getHost() + ":" + s3.getMappedPort(8333);
        }
        String found = endpoint;
        settings.add("app.storage.endpoint", () -> found);
    }

    @Autowired MockMvc mvc;
    @Autowired MongoTemplate mongo;
    @Autowired KafkaTemplate<String, String> kafka;
    @Autowired Storage storage;
    @MockitoSpyBean VirusScanner scanner;

    // A new organisation for each test: Meera manages Rohan and Neha, who are on the project. Vikram isn't
    final String org = UUID.randomUUID().toString();
    final String meera = "meera-" + org, rohan = "rohan-" + org, neha = "neha-" + org, vikram = "vikram-" + org, project = "project-" + org;
    final String asMeera = TestTokens.person(meera, org, Role.MANAGER);
    final String asRohan = TestTokens.person(rohan, org, Role.EMPLOYEE);
    final String asNeha = TestTokens.person(neha, org, Role.EMPLOYEE);
    final String asVikram = TestTokens.person(vikram, org, Role.EMPLOYEE);
    final String updates = TestTokens.service("updates-service");

    final HttpClient http = HttpClient.newHttpClient();
    Api api;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
        mongo.insertAll(List.of(
                new PersonCopy(meera, org, "Meera", Role.MANAGER, null, "ACTIVE", 1),
                new PersonCopy(rohan, org, "Rohan", Role.EMPLOYEE, meera, "ACTIVE", 1),
                new PersonCopy(neha, org, "Neha", Role.EMPLOYEE, meera, "ACTIVE", 1),
                new PersonCopy(vikram, org, "Vikram", Role.EMPLOYEE, null, "ACTIVE", 1),
                new ProjectCopy(project, org, "Warehouse move", meera, "ACTIVE", List.of(rohan, neha), 1)));
    }

    @Test
    void aPhotoIsUploadedCleanedAndSharedOnceAttached() throws Exception {
        byte[] photo = photo();
        Reply upload = start("rack e (1).jpg", "image/jpeg", photo.length);
        assertThat(upload.status()).isEqualTo(201);
        String id = upload.get("id");
        assertThat(api.get(asRohan, "/v1/files/" + id).get("status")).isEqualTo("WAITING");
        assertThat(put(upload, "image/jpeg", photo)).isEqualTo(200);
        assertThat(api.post(asRohan, "/v1/files/" + id + "/complete", null).get("status")).isEqualTo("READY");
        assertThat(api.post(asRohan, "/v1/files/" + id + "/complete", null).get("status")).isEqualTo("READY"); // safe to repeat

        // Private until it is attached, then visible to the project
        assertThat(api.get(asNeha, "/v1/files/" + id).status()).isEqualTo(404);
        assertThat(claim("claim-" + id, rohan, id).status()).isEqualTo(204);
        assertThat(api.get(asVikram, "/v1/files/" + id + "/link").status()).isEqualTo(404);
        HttpResponse<byte[]> downloaded = get(api.get(asNeha, "/v1/files/" + id + "/link").get("url"));
        assertThat(downloaded.statusCode()).isEqualTo(200);
        assertThat(downloaded.headers().firstValue("Content-Type")).hasValue("image/jpeg");
        assertThat(downloaded.headers().firstValue("Content-Disposition").orElseThrow()).startsWith("inline").contains("rack");
        assertThat(new String(photo, StandardCharsets.ISO_8859_1)).contains("SECRET");
        assertThat(new String(downloaded.body(), StandardCharsets.ISO_8859_1)).doesNotContain("SECRET");
        assertThat(storage.read("uploads/" + org + "/" + id, 1_000_000)).isEmpty(); // the original is gone
    }

    @Test
    void uploadLinksAcceptOnlyWhatWasAnnounced() throws Exception {
        byte[] photo = photo();
        Reply upload = start("a.jpg", "image/jpeg", photo.length);
        assertThat(put(upload, "text/html", photo)).isEqualTo(403);
        assertThat(put(upload, "image/jpeg", new byte[photo.length + 1])).isEqualTo(403);
        String url = upload.get("uploadUrl");
        String elsewhere = url.replace("/uploads/", "/files/");
        assertThat(http.send(HttpRequest.newBuilder(URI.create(elsewhere)).header("Content-Type", "image/jpeg")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(photo)).build(), HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);
        assertThat(get(url.substring(0, url.indexOf('?'))).statusCode()).isEqualTo(403); // the bucket isn't public
        assertThat(api.post(asRohan, "/v1/files/" + upload.get("id") + "/complete", null).code()).isEqualTo("NOT_UPLOADED");
        assertThat(put(upload, "image/jpeg", photo)).isEqualTo(200); // and it still works afterwards
        assertThat(api.post(asRohan, "/v1/files/" + upload.get("id") + "/complete", null).get("status")).isEqualTo("READY");
    }

    @Test
    void refusesFilesThatAreNotAllowed() {
        assertThat(start("a.exe", "application/octet-stream", 10).code()).isEqualTo("FILE_TYPE_NOT_SUPPORTED");
        assertThat(start("a.jpg", "image/jpeg", 10 * 1024 * 1024 + 1).code()).isEqualTo("INVALID_INPUT");
        assertThat(start("a.jpg", "image/jpeg", 0).status()).isEqualTo(400);
        assertThat(start("../a.jpg", "image/jpeg", 10).status()).isEqualTo(400);
        assertThat(api.post(asVikram, "/v1/files", body("a.jpg", "image/jpeg", 10)).status()).isEqualTo(404);
        mongo.save(new ProjectCopy(project, org, "Warehouse move", meera, "ARCHIVED", List.of(rohan, neha), 2));
        assertThat(start("a.jpg", "image/jpeg", 10).code()).isEqualTo("PROJECT_ARCHIVED");
    }

    @Test
    void rejectsVirusesAndFakePhotos() throws Exception {
        Reply virus = upload("%PDF-1.7 X5O!P%@AP $EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*".getBytes(), "application/pdf");
        assertThat(virus.get("status")).isEqualTo("REJECTED");
        assertThat(virus.get("problem")).isEqualTo("VIRUS_FOUND");
        assertThat(api.get(asRohan, "/v1/files/" + virus.get("id") + "/link").code()).isEqualTo("FILE_NOT_READY");
        assertThat(claim("c", rohan, virus.get("id")).code()).isEqualTo("FILE_NOT_READY");
        assertThat(storage.read("files/" + org + "/" + virus.get("id"), 1_000_000)).isEmpty();
        assertThat(upload("<html>".getBytes(), "image/jpeg").get("problem")).isEqualTo("NOT_WHAT_IT_CLAIMS");
    }

    @Test
    void neverLetsAFileThroughWhenTheScannerIsDown() throws Exception {
        doThrow(new IllegalStateException("down")).doCallRealMethod().when(scanner).isClean(any());
        byte[] photo = photo();
        Reply upload = start("a.jpg", "image/jpeg", photo.length);
        put(upload, "image/jpeg", photo);
        String path = "/v1/files/" + upload.get("id");
        assertThat(api.post(asRohan, path + "/complete", null).code()).isEqualTo("TRY_AGAIN_LATER");
        assertThat(api.get(asRohan, path).get("status")).isEqualTo("WAITING");
        assertThat(api.post(asRohan, path + "/complete", null).get("status")).isEqualTo("READY");
    }

    @Test
    void filesAreAttachedOnceByTheirUploaderAllOrNone() throws Exception {
        String first = upload(photo(), "image/jpeg").get("id"), second = upload(photo(), "image/jpeg").get("id");
        assertThat(claim("a", neha, first).status()).isEqualTo(409);
        assertThat(claim("a", rohan, first, "missing").status()).isEqualTo(409);
        assertThat(mongo.findById(first, StoredFile.class).claimId()).isNull();

        List<Integer> statuses;
        try (var pool = Executors.newFixedThreadPool(6)) { // six updates want the same files
            statuses = pool.invokeAll(IntStream.range(0, 6).<Callable<Integer>>mapToObj(i -> () -> claim("claim" + i, rohan, first, second).status()).toList())
                    .stream().map(call -> call.resultNow()).toList();
        }
        assertThat(statuses).containsOnlyOnce(204).contains(409);
        String winner = mongo.findById(first, StoredFile.class).claimId();
        assertThat(mongo.findById(second, StoredFile.class).claimId()).isEqualTo(winner);
        assertThat(claim(winner, rohan, first, second).status()).isEqualTo(204); // a retry of the same update
        assertThat(api.delete(asRohan, "/v1/files/" + first).code()).isEqualTo("FILE_ATTACHED");
    }

    @Test
    void onlyUpdatesServiceAttachesFiles() {
        String body = "{\"claimId\":\"c\",\"organisationId\":\"o\",\"personId\":\"p\",\"projectId\":\"p\",\"fileIds\":[\"f\"]}";
        assertThat(api.post(asRohan, "/internal/files/claim", body).status()).isEqualTo(403);
        assertThat(api.post(TestTokens.service("notification-service"), "/internal/files/claim", body).status()).isEqualTo(403);
    }

    @Test
    void deletedAndUnusedFilesLeaveStorage() throws Exception {
        String unwanted = upload(photo(), "image/jpeg").get("id"), forgotten = upload(photo(), "image/jpeg").get("id"),
                attached = upload(photo(), "image/jpeg").get("id"), kept = upload(photo(), "image/jpeg").get("id");
        claim("a", rohan, attached);
        claim("b", rohan, kept);
        Instant twoDaysAgo = Instant.now().minus(Duration.ofDays(2));
        mongo.updateMulti(Query.query(Criteria.where("_id").in(forgotten, kept)), Update.update("createdAt", twoDaysAgo), StoredFile.class);

        assertThat(api.delete(asNeha, "/v1/files/" + unwanted).status()).isEqualTo(404);
        assertThat(api.delete(asRohan, "/v1/files/" + unwanted).status()).isEqualTo(204);
        assertThat(api.get(asRohan, "/v1/files/" + unwanted).status()).isEqualTo(404);
        new TestEvents(kafka, org).send(Topics.THREAD, "task", "COMMENT_DELETED", rohan,
                new ThreadEntry("c1", "task", project, null, null, null, null, List.of(attached)));

        for (String id : List.of(unwanted, forgotten, attached)) {
            Awaitility.await().untilAsserted(() -> assertThat(mongo.findById(id, StoredFile.class)).isNull());
            assertThat(storage.read("files/" + org + "/" + id, 1_000_000)).isEmpty();
        }
        assertThat(storage.read("files/" + org + "/" + kept, 1_000_000)).isPresent();
    }

    // Helpers

    private Reply start(String name, String contentType, long size) {
        return api.post(asRohan, "/v1/files", body(name, contentType, size));
    }

    private String body(String name, String contentType, long size) {
        return "{\"projectId\":\"%s\",\"name\":\"%s\",\"contentType\":\"%s\",\"sizeBytes\":%d}".formatted(project, name, contentType, size);
    }

    private Reply upload(byte[] content, String contentType) throws Exception {
        Reply upload = start("file", contentType, content.length);
        assertThat(put(upload, contentType, content)).isEqualTo(200);
        return api.post(asRohan, "/v1/files/" + upload.get("id") + "/complete", null);
    }

    private int put(Reply upload, String contentType, byte[] content) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(upload.get("uploadUrl"))).header("Content-Type", contentType)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(content)).build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private HttpResponse<byte[]> get(String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private Reply claim(String claimId, String personId, String... fileIds) {
        return api.post(updates, "/internal/files/claim", "{\"claimId\":\"%s\",\"organisationId\":\"%s\",\"personId\":\"%s\",\"projectId\":\"%s\",\"fileIds\":[\"%s\"]}"
                .formatted(claimId, org, personId, project, String.join("\",\"", fileIds)));
    }

    private static byte[] photo() throws Exception {
        try (var in = MediaServiceTest.class.getResourceAsStream("/photo.jpg")) {
            return in.readAllBytes();
        }
    }
}
