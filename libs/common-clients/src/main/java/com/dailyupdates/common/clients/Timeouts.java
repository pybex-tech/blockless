package com.dailyupdates.common.clients;

import java.net.http.HttpClient;
import java.time.Duration;

import org.springframework.http.client.JdkClientHttpRequestFactory;

/** How long to wait for an answer: 2 seconds inside our own network, 5 outside it, and 15 for slow questions. */
public final class Timeouts {

    private Timeouts() {
    }

    public static JdkClientHttpRequestFactory internal() {
        return requests(Duration.ofSeconds(1), Duration.ofSeconds(2));
    }

    public static JdkClientHttpRequestFactory outside() {
        return requests(Duration.ofSeconds(2), Duration.ofSeconds(5));
    }

    /** For large answers, or a service of ours that has to ask an outside one first. */
    public static JdkClientHttpRequestFactory slow() {
        return requests(Duration.ofSeconds(2), Duration.ofSeconds(15));
    }

    private static JdkClientHttpRequestFactory requests(Duration connect, Duration read) {
        var requests = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(connect).build());
        requests.setReadTimeout(read);
        return requests;
    }
}
