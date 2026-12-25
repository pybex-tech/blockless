package com.dailyupdates.calendar;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Behaves like the parts of Microsoft we use, according to its documentation, limits included. Each test has its own company. */
class FakeMicrosoft {

    static final String CLIENT = "our-client-id", SECRET = "our-client-secret", CALLBACK = "https://api.example.com/v1/integrations/microsoft/callback";
    static final String GLOBAL_ADMIN = "62e90394-69f5-4237-9190-012177145e10", ORDINARY_USER = "b79fbf4d-3ef9-4689-8143-76b194e85509";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    static class Company {
        final Map<String, Map<String, Object>> users = new ConcurrentHashMap<>();
        final Map<String, List<Map<String, Object>>> calendars = new ConcurrentHashMap<>();
        final Map<String, List<Map<String, Object>>> shifts = new ConcurrentHashMap<>();
        final Set<String> teams = ConcurrentHashMap.newKeySet();
        final Set<String> brokenCalendars = ConcurrentHashMap.newKeySet();
        final Set<String> withoutMailbox = ConcurrentHashMap.newKeySet();
        final Set<String> withTeamsApp = ConcurrentHashMap.newKeySet();
        /** Paths that answer with this status, and for how many more requests. */
        final Map<String, int[]> failures = new ConcurrentHashMap<>();
        final List<String> requests = new CopyOnWriteArrayList<>();
        final List<JsonNode> alerts = new CopyOnWriteArrayList<>();
        volatile boolean removedUs;

        void user(String id, String mail, String signInName) {
            Map<String, Object> user = new HashMap<>(Map.of("id", id, "userPrincipalName", signInName));
            user.put("mail", mail);
            users.put(id, user);
        }

        void outlook(String address, String status, String start, String end) {
            calendars.computeIfAbsent(address, key -> new CopyOnWriteArrayList<>()).add(Map.of("status", status, "subject", "Secret operation",
                    "isPrivate", false, "start", Map.of("dateTime", start + ":00.0000000", "timeZone", "UTC"),
                    "end", Map.of("dateTime", end + ":00.0000000", "timeZone", "UTC")));
        }

        void fail(String path, int status, int times) {
            failures.put(path, new int[] {status, times});
        }
    }

    private record SignIn(String tenant, String nonce, String challenge, String audience, String role) {
    }

    final Map<String, Company> companies = new ConcurrentHashMap<>();
    private final Map<String, SignIn> signIns = new ConcurrentHashMap<>();
    private final RSAKey key;
    private final HttpServer server;

    FakeMicrosoft() {
        try {
            key = new RSAKeyGenerator(2048).keyID("ms").generate();
            server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::answer);
        server.start();
    }

    String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    /** What the browser gets after someone signs in on the page we sent it to. */
    String signIn(String signInUrl, String role, String actualTenant) {
        return signIn(signInUrl, role, actualTenant, CLIENT);
    }

    String signIn(String signInUrl, String role, String actualTenant, String audience) {
        Map<String, String> query = form(signInUrl.substring(signInUrl.indexOf('?') + 1));
        String code = "code-" + signIns.size();
        signIns.put(code, new SignIn(actualTenant, query.get("nonce"), query.get("code_challenge"), audience, role));
        return code;
    }

    private void answer(HttpExchange exchange) throws IOException {
        try (exchange) {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Object[] reply;
            try {
                reply = answer(exchange, exchange.getRequestURI().getPath(), body);
            } catch (Exception e) {
                e.printStackTrace();
                reply = reply(400, Map.of("error", Map.of("code", "BadRequest", "message", e.toString())));
            }
            byte[] bytes = reply[1] instanceof String text ? text.getBytes(StandardCharsets.UTF_8) : JSON.writeValueAsBytes(reply[1]);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            if ((int) reply[0] == 429) {
                exchange.getResponseHeaders().set("Retry-After", "1");
            }
            exchange.sendResponseHeaders((int) reply[0], (int) reply[0] == 204 ? -1 : bytes.length);
            if ((int) reply[0] != 204) {
                exchange.getResponseBody().write(bytes);
            }
        }
    }

    private Object[] answer(HttpExchange exchange, String path, String body) throws Exception {
        if (path.endsWith("/discovery/v2.0/keys")) {
            return reply(200, new JWKSet(key).toString());
        }
        if (path.endsWith("/oauth2/v2.0/token")) {
            return token(path.split("/")[1], form(body));
        }
        String tenant = exchange.getRequestHeaders().getFirst("Authorization").replace("Bearer token-for-", "");
        Company company = companies.get(tenant);
        String query = exchange.getRequestURI().getRawQuery();
        Map<String, String> parameters = query == null ? Map.of() : form(query);
        company.requests.add(exchange.getRequestMethod() + " " + path);
        for (var failure : company.failures.entrySet()) {
            if (path.contains(failure.getKey()) && failure.getValue()[1]-- > 0) {
                return error(failure.getValue()[0], "AsAsked");
            }
        }
        String[] parts = path.split("/"); // "", "v1.0", ...
        if (path.equals("/v1.0/users")) {
            return users(company, parameters.get("$filter"));
        }
        if (path.endsWith("/calendar/getSchedule")) {
            return schedules(company, parts[3], JSON.readTree(body), exchange.getRequestHeaders().getFirst("Prefer"));
        }
        if (path.equals("/v1.0/teams")) { // in two pages
            List<String> teams = company.teams.stream().sorted().toList();
            boolean second = parameters.containsKey("$skiptoken");
            Map<String, Object> page = new HashMap<>(Map.of("value", (second ? teams.stream().skip(1) : teams.stream().limit(1)).map(id -> Map.of("id", id)).toList()));
            if (!second && teams.size() > 1) {
                page.put("@odata.nextLink", url() + "/v1.0/teams?$skiptoken=2".replace("$", "%24"));
            }
            return reply(200, page);
        }
        if (path.endsWith("/schedule/timesOff")) {
            return timesOff(company, parts[3], parameters.get("$filter"));
        }
        if (path.endsWith("/teamwork/sendActivityNotification")) {
            if (!company.withTeamsApp.contains(parts[3])) {
                return error(403, "Forbidden");
            }
            company.alerts.add(JSON.readTree(body));
            return reply(204, "");
        }
        return error(404, "NotFound");
    }

    private Object[] token(String tenant, Map<String, String> form) throws Exception {
        if (!CLIENT.equals(form.get("client_id")) || !SECRET.equals(form.get("client_secret"))) {
            return reply(401, Map.of("error", "invalid_client", "error_codes", List.of(7000215)));
        }
        if (form.get("grant_type").equals("client_credentials")) {
            Company company = companies.get(tenant);
            if (company == null || company.removedUs) {
                return reply(400, Map.of("error", "unauthorized_client", "error_codes", List.of(700016)));
            }
            return reply(200, Map.of("access_token", "token-for-" + tenant, "expires_in", 1, "token_type", "Bearer"));
        }
        SignIn signIn = signIns.remove(form.get("code"));
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(form.get("code_verifier").getBytes(StandardCharsets.US_ASCII)));
        if (signIn == null || !challenge.equals(signIn.challenge()) || !CALLBACK.equals(form.get("redirect_uri"))) {
            return reply(400, Map.of("error", "invalid_grant", "error_codes", List.of(501481)));
        }
        var claims = new JWTClaimsSet.Builder().issuer(url() + "/" + signIn.tenant() + "/v2.0").audience(signIn.audience())
                .claim("tid", signIn.tenant()).claim("nonce", signIn.nonce()).issueTime(new Date()).expirationTime(Date.from(Instant.now().plusSeconds(3600)));
        if (signIn.role() != null) {
            claims.claim("wids", List.of(signIn.role()));
        }
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("ms").build(), claims.build());
        jwt.sign(new RSASSASigner(key));
        return reply(200, Map.of("access_token", "x", "id_token", jwt.serialize(), "expires_in", 3600));
    }

    private Object[] users(Company company, String filter) {
        Matcher matcher = Pattern.compile("mail in \\((.*)\\) or userPrincipalName in \\((.*)\\)").matcher(filter);
        if (!matcher.matches()) {
            throw new IllegalArgumentException(filter);
        }
        List<String> mails = quoted(matcher.group(1)), names = quoted(matcher.group(2));
        if (mails.size() + names.size() > 15) {
            throw new IllegalArgumentException("Too many child clauses specified in search filter expression");
        }
        return reply(200, Map.of("value", company.users.values().stream()
                .filter(user -> mails.contains(user.get("mail")) || names.contains(user.get("userPrincipalName"))).toList()));
    }

    private static List<String> quoted(String list) {
        return Arrays.stream(list.split("(?<='),(?=')")).map(text -> text.substring(1, text.length() - 1).replace("''", "'")).toList();
    }

    private Object[] schedules(Company company, String mailbox, JsonNode question, String prefer) {
        List<String> addresses = new ArrayList<>();
        question.path("schedules").forEach(address -> addresses.add(address.asString()));
        if (addresses.size() > 20 || !"outlook.timezone=\"UTC\"".equals(prefer) || !question.path("startTime").path("timeZone").asString().equals("UTC")) {
            throw new IllegalArgumentException("Not a valid question: " + question);
        }
        if (!company.users.containsKey(mailbox) || company.withoutMailbox.contains(mailbox)) {
            return error(404, "MailboxNotEnabledForRESTAPI");
        }
        return reply(200, Map.of("value", addresses.stream().map(address -> company.brokenCalendars.contains(address)
                ? Map.of("scheduleId", address, "error", Map.of("responseCode", "ErrorTimeoutExpired", "message", "x"))
                : Map.of("scheduleId", address.toUpperCase(), "availabilityView", "0", "scheduleItems", company.calendars.getOrDefault(address, List.of())))
                .toList()));
    }

    private Object[] timesOff(Company company, String team, String filter) {
        Matcher matcher = Pattern.compile("sharedTimeOff/startDateTime ge (\\S+Z) and sharedTimeOff/endDateTime le (\\S+Z)").matcher(filter);
        if (!matcher.matches()) {
            throw new IllegalArgumentException(filter);
        }
        if (!company.shifts.containsKey(team)) {
            return error(404, "NotFound");
        }
        Instant from = Instant.parse(matcher.group(1)), to = Instant.parse(matcher.group(2));
        return reply(200, Map.of("value", company.shifts.get(team).stream().filter(item -> !(item.get("sharedTimeOff") instanceof Map<?, ?> shared)
                || !Instant.parse((String) shared.get("startDateTime")).isBefore(from) && !Instant.parse((String) shared.get("endDateTime")).isAfter(to)).toList()));
    }

    private static Object[] error(int status, String code) {
        return reply(status, Map.of("error", Map.of("code", code, "message", "x")));
    }

    private static Object[] reply(int status, Object body) {
        return new Object[] {status, body};
    }

    static Map<String, String> form(String text) {
        return Arrays.stream(text.split("&")).map(pair -> pair.split("=", 2)).collect(Collectors.toMap(
                pair -> URLDecoder.decode(pair[0], StandardCharsets.UTF_8), pair -> URLDecoder.decode(pair[1], StandardCharsets.UTF_8)));
    }
}
