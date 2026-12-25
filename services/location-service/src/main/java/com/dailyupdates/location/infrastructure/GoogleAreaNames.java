package com.dailyupdates.location.infrastructure;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import com.dailyupdates.common.clients.Timeouts;
import com.dailyupdates.location.application.AreaNames;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.observation.ObservationRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.Assert;
import org.springframework.web.client.RestClient;

/** Google's Geocoding API v4. Google gets the coordinates, but not whose they are. */
class GoogleAreaNames implements AreaNames {

    private static final Logger log = LoggerFactory.getLogger(GoogleAreaNames.class);
    /** From the smallest useful area up. Streets and house numbers are left out on purpose. */
    private static final List<String> AREAS = List.of("sublocality_level_1", "sublocality", "neighborhood", "locality",
            "administrative_area_level_3", "administrative_area_level_2");

    private record Part(String longText, List<String> types) {
    }

    private record Result(List<Part> addressComponents) {
    }

    private record Reply(List<Result> results) {
    }

    private final RestClient http;
    private final CircuitBreaker circuit = CircuitBreaker.ofDefaults("google-maps");

    GoogleAreaNames(RestClient.Builder builder, String url, String key) {
        Assert.hasText(key, "Set GOOGLE_MAPS_API_KEY");
        // The address holds coordinates, so these calls must not appear in traces
        this.http = builder.baseUrl(url).requestFactory(Timeouts.internal()).observationRegistry(ObservationRegistry.NOOP)
                .defaultHeader("X-Goog-Api-Key", key).defaultHeader("X-Goog-FieldMask", "results.addressComponents").build();
    }

    @Override
    public Optional<Area> find(double lat, double lng) {
        try {
            Reply reply = circuit.executeSupplier(() -> http.get()
                    .uri("/v4/geocode/location/{lat},{lng}?languageCode=en", plain(lat), plain(lng)).retrieve().body(Reply.class));
            List<Part> parts = reply == null || reply.results() == null ? List.of() : reply.results().stream()
                    .filter(result -> result.addressComponents() != null).flatMap(result -> result.addressComponents().stream()).toList();
            return AREAS.stream().flatMap(type -> named(parts, type).stream()).findFirst()
                    .map(area -> new Area(area, named(parts, "locality").orElse(null)));
        } catch (RuntimeException e) {
            log.warn("No area name from Google: {}", e.getClass().getSimpleName()); // the message holds the coordinates
            return Optional.empty();
        }
    }

    /** Never in the form 1.0E-5. */
    private static String plain(double degrees) {
        return BigDecimal.valueOf(degrees).toPlainString();
    }

    private static Optional<String> named(List<Part> parts, String type) {
        return parts.stream().filter(part -> part.types() != null && part.types().contains(type)).map(Part::longText).findFirst();
    }
}
