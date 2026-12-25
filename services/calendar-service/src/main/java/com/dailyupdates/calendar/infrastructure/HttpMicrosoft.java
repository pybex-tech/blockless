package com.dailyupdates.calendar.infrastructure;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.dailyupdates.calendar.application.Microsoft;
import com.dailyupdates.calendar.application.Microsoft.MicrosoftException.Kind;
import com.dailyupdates.calendar.application.MicrosoftProperties;
import com.dailyupdates.common.clients.Timeouts;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.micrometer.observation.ObservationRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;

/** Microsoft Graph, version 1.0. Reads only what we need: a calendar entry's title, for example, is never even parsed. */
@Component
class HttpMicrosoft implements Microsoft {

    private static final Logger log = LoggerFactory.getLogger(HttpMicrosoft.class);
    /** Microsoft allows 15 conditions in one filter, and each address needs two. */
    private static final int ADDRESSES_AT_ONCE = 7;
    private static final int ATTEMPTS = 3;
    private static final Duration LONGEST_PAUSE = Duration.ofSeconds(20);
    private static final Duration PAUSE = Duration.ofSeconds(1);

    private record Items<T>(List<T> value, @JsonProperty("@odata.nextLink") String nextLink) {
    }

    private record User(String id, String mail, String userPrincipalName) {
    }

    private record Time(String dateTime) {
        Instant inUtc() {
            return LocalDateTime.parse(dateTime).toInstant(ZoneOffset.UTC);
        }
    }

    private record ScheduleItem(String status, Time start, Time end) {
    }

    private record ScheduleError(String responseCode) {
    }

    private record Schedule(String scheduleId, List<ScheduleItem> scheduleItems, ScheduleError error) {
    }

    private record Team(String id) {
    }

    private record TimeOffItem(Instant startDateTime, Instant endDateTime) {
    }

    /** @param sharedTimeOff null while only managers can see it */
    private record TimeOff(String userId, TimeOffItem sharedTimeOff) {
    }

    private final MicrosoftSignIn signIn;
    private final MicrosoftProperties properties;
    private final RestClient reading;
    private final RestClient sending;

    HttpMicrosoft(MicrosoftSignIn signIn, MicrosoftProperties properties, RestClient.Builder builder) {
        this.signIn = signIn;
        this.properties = properties;
        // The addresses hold e-mail addresses, so these calls must not appear in traces
        builder.baseUrl(properties.graphUrl()).observationRegistry(ObservationRegistry.NOOP);
        this.reading = builder.clone().requestFactory(Timeouts.slow()).build();
        this.sending = builder.clone().requestFactory(Timeouts.outside()).build();
    }

    @Override
    public URI approvalPage(String state) {
        return signIn.approvalPage(state);
    }

    @Override
    public URI signInPage(String tenant, String state, String nonce, String codeChallenge) {
        return signIn.signInPage(tenant, state, nonce, codeChallenge);
    }

    @Override
    public Optional<String> companyOf(String tenant, String code, String codeVerifier, String nonce) {
        return signIn.companyOf(tenant, code, codeVerifier, nonce);
    }

    @Override
    public Map<String, Account> accounts(String tenantId, Collection<String> emails) {
        List<String> all = List.copyOf(emails);
        Map<String, Account> found = new HashMap<>();
        for (int start = 0; start < all.size(); start += ADDRESSES_AT_ONCE) {
            List<String> some = all.subList(start, Math.min(start + ADDRESSES_AT_ONCE, all.size()));
            String list = some.stream().map(email -> "'" + email.replace("'", "''") + "'").collect(Collectors.joining(",", "(", ")"));
            List<User> users = list(tenantId, uri("/v1.0/users", Map.of("$select", "id,mail,userPrincipalName",
                    "$filter", "mail in " + list + " or userPrincipalName in " + list)), new ParameterizedTypeReference<Items<User>>() { });
            for (String email : some) {
                users.stream().filter(user -> email.equalsIgnoreCase(user.mail())).findFirst()
                        .or(() -> users.stream().filter(user -> email.equalsIgnoreCase(user.userPrincipalName())).findFirst())
                        .ifPresent(user -> found.put(email, new Account(user.id(), user.mail() == null ? user.userPrincipalName() : user.mail())));
            }
        }
        return found;
    }

    @Override
    public Map<String, List<Period>> outOfOffice(String tenantId, String mailbox, List<String> addresses, Instant from, Instant to) {
        Map<String, Object> question = Map.of("schedules", addresses, "startTime", utc(from), "endTime", utc(to), "availabilityViewInterval", 1440);
        List<Schedule> schedules = patiently(tenantId, graph -> graph.post().uri("/v1.0/users/{id}/calendar/getSchedule", mailbox)
                .header("Prefer", "outlook.timezone=\"UTC\"").body(question)
                .retrieve().body(new ParameterizedTypeReference<Items<Schedule>>() { })).value();
        Map<String, String> asAsked = addresses.stream().collect(Collectors.toMap(String::toLowerCase, Function.identity(), (one, same) -> one));
        Map<String, List<Period>> leave = new HashMap<>();
        for (Schedule schedule : schedules) {
            String address = asAsked.get(schedule.scheduleId().toLowerCase());
            if (schedule.error() != null) {
                log.info("Outlook can't show one calendar: {}", schedule.error().responseCode());
            } else if (address != null) {
                leave.put(address, schedule.scheduleItems() == null ? List.of() : schedule.scheduleItems().stream()
                        .filter(item -> "oof".equalsIgnoreCase(item.status()))
                        .map(item -> new Period(item.start().inUtc(), item.end().inUtc())).toList());
            }
        }
        return leave;
    }

    @Override
    public List<String> teams(String tenantId) {
        return list(tenantId, uri("/v1.0/teams", Map.of("$select", "id")), new ParameterizedTypeReference<Items<Team>>() { })
                .stream().map(Team::id).toList();
    }

    @Override
    public Map<String, List<Period>> timeOff(String tenantId, String teamId, Instant from, Instant to) {
        // Microsoft can't use the same field twice in this filter, so "starts before X and ends after Y" isn't possible
        String filter = "sharedTimeOff/startDateTime ge " + from.truncatedTo(ChronoUnit.SECONDS)
                + " and sharedTimeOff/endDateTime le " + to.truncatedTo(ChronoUnit.SECONDS);
        return list(tenantId, uri("/v1.0/teams/" + teamId + "/schedule/timesOff", Map.of("$filter", filter)),
                new ParameterizedTypeReference<Items<TimeOff>>() { }).stream()
                .filter(item -> item.userId() != null && item.sharedTimeOff() != null)
                .collect(Collectors.groupingBy(TimeOff::userId, Collectors.mapping(
                        item -> new Period(item.sharedTimeOff().startDateTime(), item.sharedTimeOff().endDateTime()), Collectors.toList())));
    }

    @Override
    public void alert(String tenantId, String accountId, String title, String body) {
        String link = UriComponentsBuilder.fromUriString("https://teams.microsoft.com/l/entity/{app}/home")
                .buildAndExpand(properties.teamsAppId()).toUriString();
        Map<String, Object> alert = Map.of(
                "topic", Map.of("source", "text", "value", "Daily Updates", "webUrl", link),
                "activityType", "systemDefault", // lets us write any text, without listing each kind of alert in the Teams app
                "previewText", Map.of("content", body == null ? title : body),
                "templateParameters", List.of(Map.of("name", "systemDefaultText", "value", title)));
        once(sending, tenantId, graph -> graph.post().uri("/v1.0/users/{id}/teamwork/sendActivityNotification", accountId).body(alert)
                .retrieve().toBodilessEntity());
    }

    private static Map<String, String> utc(Instant time) {
        return Map.of("dateTime", LocalDateTime.ofInstant(time, ZoneOffset.UTC).toString(), "timeZone", "UTC");
    }

    private URI uri(String path, Map<String, String> query) {
        var uri = UriComponentsBuilder.fromUriString(properties.graphUrl()).path(path);
        Map<String, Object> values = new HashMap<>();
        query.forEach((name, value) -> {
            String variable = name.substring(1);
            uri.queryParam(name, "{" + variable + "}");
            values.put(variable, value);
        });
        return uri.encode().buildAndExpand(values).toUri();
    }

    private <T> List<T> list(String tenantId, URI first, ParameterizedTypeReference<Items<T>> type) {
        List<T> all = new ArrayList<>();
        URI next = first;
        while (next != null) {
            URI page = next;
            Items<T> items = patiently(tenantId, graph -> graph.get().uri(page).retrieve().body(type));
            all.addAll(items.value());
            next = items.nextLink() == null ? null : URI.create(items.nextLink());
            if (next != null && !items.nextLink().startsWith(properties.graphUrl() + "/")) { // it would get our token
                throw new MicrosoftException(Kind.REFUSED, "the next page is somewhere else");
            }
        }
        return all;
    }

    /** Tries again if Microsoft is busy for a moment. Only for reading. */
    private <T> T patiently(String tenantId, Function<RestClient, T> request) {
        for (int attempt = 1; ; attempt++) {
            try {
                return once(reading, tenantId, request);
            } catch (MicrosoftException e) {
                if (e.kind() == Kind.NOT_ALLOWED) { // a permission approved later only shows in a new token
                    signIn.forget(tenantId);
                }
                Duration pause = e.retryAfter() == null ? PAUSE.multipliedBy(attempt) : e.retryAfter();
                if (e.kind() != Kind.NOT_ANSWERING || attempt == ATTEMPTS || pause.compareTo(LONGEST_PAUSE) > 0) {
                    throw e;
                }
                sleep(pause);
            }
        }
    }

    private <T> T once(RestClient http, String tenantId, Function<RestClient, T> request) {
        String token = signIn.accessToken(tenantId);
        RestClient graph = http.mutate().requestInitializer(call -> call.getHeaders().setBearerAuth(token)).build();
        try {
            return request.apply(graph);
        } catch (HttpClientErrorException e) {
            throw switch (e.getStatusCode().value()) {
                case 401 -> {
                    signIn.forget(tenantId);
                    yield new MicrosoftException(Kind.NOT_ANSWERING, "Microsoft Graph refused our token");
                }
                case 403 -> new MicrosoftException(Kind.NOT_ALLOWED, "Microsoft Graph says we may not do this");
                case 404 -> new MicrosoftException(Kind.NOT_FOUND, "Microsoft Graph found nothing");
                case 429 -> new MicrosoftException(Kind.NOT_ANSWERING, "Microsoft Graph says we ask too often", retryAfter(e));
                default -> new MicrosoftException(Kind.REFUSED, "Microsoft Graph answered " + e.getStatusCode().value());
            };
        } catch (HttpServerErrorException e) {
            throw new MicrosoftException(Kind.NOT_ANSWERING, "Microsoft Graph answered " + e.getStatusCode().value(), retryAfter(e));
        } catch (RestClientException e) {
            throw new MicrosoftException(Kind.NOT_ANSWERING, "no answer from Microsoft Graph: " + e.getClass().getSimpleName());
        }
    }

    private static Duration retryAfter(HttpStatusCodeException e) {
        HttpHeaders headers = e.getResponseHeaders();
        String seconds = headers == null ? null : headers.getFirst(HttpHeaders.RETRY_AFTER);
        return seconds != null && seconds.matches("\\d{1,5}") ? Duration.ofSeconds(Long.parseLong(seconds)) : null;
    }

    private static void sleep(Duration pause) {
        try {
            Thread.sleep(pause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MicrosoftException(Kind.NOT_ANSWERING, "stopped while waiting");
        }
    }
}
