package com.dailyupdates.location.infrastructure;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import com.dailyupdates.location.application.AreaNames.Area;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Against a stand-in that answers in the format of Google's documentation. */
@ExtendWith(OutputCaptureExtension.class)
class GoogleAreaNamesTest {

    private final List<String> asked = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    private volatile String answer;
    private HttpServer google;
    private GoogleAreaNames names;

    @BeforeEach
    void start() throws Exception {
        google = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        google.createContext("/", exchange -> {
            asked.add(exchange.getRequestURI() + " " + exchange.getRequestHeaders().getFirst("X-Goog-Api-Key")
                    + " " + exchange.getRequestHeaders().getFirst("X-Goog-FieldMask"));
            byte[] body = answer.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        google.start();
        names = new GoogleAreaNames(RestClient.builder(), "http://localhost:" + google.getAddress().getPort(), "the-key");
    }

    @AfterEach
    void stop() {
        google.stop(0);
    }

    @Test
    void picksTheAreaAndTheCity() {
        answer = """
                {"results": [{"addressComponents": [
                  {"longText": "12", "types": ["street_number"]}, {"longText": "Fergusson College Road", "types": ["route"]},
                  {"longText": "Shivajinagar", "shortText": "Shivajinagar", "types": ["sublocality_level_1", "sublocality", "political"], "languageCode": "en"},
                  {"longText": "Pune", "types": ["locality", "political"]}, {"longText": "Maharashtra", "types": ["administrative_area_level_1", "political"]}]}]}""";
        assertThat(names.find(18.5308, 73.8475)).contains(new Area("Shivajinagar", "Pune"));
        assertThat(asked).containsExactly("/v4/geocode/location/18.5308,73.8475?languageCode=en the-key results.addressComponents");
        names.find(0.00001, -0.5);
        assertThat(asked.getLast()).startsWith("/v4/geocode/location/0.000010,-0.5?");
    }

    @Test
    void usesWhatThereIs() {
        answer = "{\"results\": [{\"addressComponents\": [{\"longText\": \"Mulshi\", \"types\": [\"administrative_area_level_3\"]}]}]}";
        assertThat(names.find(18.5, 73.4)).contains(new Area("Mulshi", null));
        answer = "{}";
        assertThat(names.find(0, 0)).isEmpty();
    }

    @Test
    void failuresGiveNoNameAndNeverLogTheCoordinates(CapturedOutput output) {
        answer = "{}";
        status = 403;
        assertThat(names.find(18.5308, 73.8475)).isEmpty();
        google.stop(0);
        assertThat(names.find(18.5308, 73.8475)).isEmpty();
        assertThat(output).contains("No area name from Google").doesNotContain("18.5308");
    }

    @Test
    void needsAKey() {
        assertThatThrownBy(() -> new GoogleAreaNames(RestClient.builder(), "http://localhost", "")).hasMessageContaining("GOOGLE_MAPS_API_KEY");
    }
}
