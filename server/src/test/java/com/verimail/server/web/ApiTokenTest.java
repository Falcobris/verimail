package com.verimail.server.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "verimail.monitor.enabled=false",
                "verimail.api-token=secret-token",
                "verimail.account=test@example.com"
        }
)
class ApiTokenTest {

    @LocalServerPort
    int port;

    private final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<String> get(String path, Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET();
        headers.forEach(builder::header);
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void protectsEndpointsWithApiToken() throws Exception {
        HttpResponse<String> noToken = get("/codes", Map.of());
        assertEquals(401, noToken.statusCode());
        assertTrue(noToken.body().contains("unauthorized"));

        HttpResponse<String> wrongToken = get("/codes", Map.of("X-Api-Token", "wrong"));
        assertEquals(401, wrongToken.statusCode());

        HttpResponse<String> ok = get("/codes", Map.of("X-Api-Token", "secret-token"));
        assertEquals(200, ok.statusCode());
        assertTrue(ok.body().contains("\"codes\""));

        HttpResponse<String> health = get("/health", Map.of("X-Api-Token", "secret-token"));
        assertEquals(200, health.statusCode());

        // Preflight-запрос не требует токена (как и в прежнем сервере).
        HttpRequest preflight = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/codes"))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", "chrome-extension://abcdefghijklmnopabcdefghijklmnop")
                .header("Access-Control-Request-Method", "GET")
                .build();
        HttpResponse<String> preflightResponse =
                http.send(preflight, HttpResponse.BodyHandlers.ofString());
        assertEquals(204, preflightResponse.statusCode());
    }
}
