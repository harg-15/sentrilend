package com.sentrilend.web;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Over real HTTP, because MockMvc doesn't put the filters in the order the server does. Needs Redis. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class RateLimitOrderTest {

    @Value("${local.server.port}")
    private int port;

    @Test
    void requestsWithoutALoginAreLimitedToo() throws Exception {
        List<Integer> statuses = new ArrayList<>();
        try (HttpClient http = HttpClient.newHttpClient()) {
            HttpRequest upload = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/settlements/batch"))
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            for (int i = 0; i < 40; i++) {
                statuses.add(http.send(upload, HttpResponse.BodyHandlers.discarding()).statusCode());
            }
        }
        assertThat(statuses).contains(401, 429).containsOnly(401, 429);
    }
}
