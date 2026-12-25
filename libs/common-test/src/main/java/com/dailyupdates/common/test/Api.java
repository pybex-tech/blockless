package com.dailyupdates.common.test;

import java.util.UUID;

import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Small helper for calling the API in tests. */
public class Api {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final MockMvc mvc;

    public Api(MockMvc mvc) {
        this.mvc = mvc;
    }

    public record Reply(int status, String text) {
        public JsonNode json() {
            return JSON.readTree(text);
        }

        public String get(String field) {
            return json().path(field).asString();
        }

        public String code() {
            return get("code");
        }
    }

    public Reply get(String token, String path) {
        return call(HttpMethod.GET, token, path, null, null, null);
    }

    /** Sends a new Idempotency-Key each time. */
    public Reply post(String token, String path, String body) {
        return call(HttpMethod.POST, token, path, body, "Idempotency-Key", UUID.randomUUID().toString());
    }

    public Reply postOnce(String token, String path, String body, String key) {
        return call(HttpMethod.POST, token, path, body, "Idempotency-Key", key);
    }

    public Reply patch(String token, String path, Object version, String body) {
        return call(HttpMethod.PATCH, token, path, body, "If-Match", version);
    }

    public Reply put(String token, String path, Object version, String body) {
        return call(HttpMethod.PUT, token, path, body, "If-Match", version);
    }

    public Reply delete(String token, String path) {
        return call(HttpMethod.DELETE, token, path, null, null, null);
    }

    private Reply call(HttpMethod method, String token, String path, String body, String header, Object value) {
        try {
            var request = MockMvcRequestBuilders.request(method, path);
            if (token != null) {
                request.header("Authorization", token);
            }
            if (header != null && value != null) {
                request.header(header, value);
            }
            if (body != null) {
                request.contentType(MediaType.APPLICATION_JSON).content(body);
            }
            MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
            return new Reply(response.getStatus(), response.getContentAsString());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
