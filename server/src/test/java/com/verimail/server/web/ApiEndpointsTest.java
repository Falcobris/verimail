package com.verimail.server.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.verimail.server.model.CodeEntry;
import com.verimail.server.service.CodeStorage;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "verimail.monitor.enabled=false",
                "verimail.account=test@example.com",
                "verimail.api-token="
        }
)
class ApiEndpointsTest {

    private static final String EXT_ORIGIN = "chrome-extension://abcdefghijklmnopabcdefghijklmnop";

    @LocalServerPort
    int port;

    @Autowired
    CodeStorage codeStorage;

    @Autowired
    ObjectMapper objectMapper;

    private final HttpClient http = HttpClient.newHttpClient();
    private String baseUrl;

    @BeforeEach
    void setUp() {
        codeStorage.clear();
        baseUrl = "http://127.0.0.1:" + port;
    }

    private HttpResponse<String> request(String method, String path, Map<String, String> headers)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path));
        headers.forEach(builder::header);
        if ("GET".equals(method)) builder.GET();
        else builder.method(method, HttpRequest.BodyPublishers.noBody());
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode json(HttpResponse<String> response) throws Exception {
        return objectMapper.readTree(response.body());
    }

    private static CodeEntry entry(String id, String code, long receivedAtMs) {
        return new CodeEntry(
                id, code, "high", "Код", "GitHub", "noreply@example.com", "example.com",
                List.of("example.com"), receivedAtMs, null, "INBOX", 1L);
    }

    @Test
    void healthReturnsServerAndMailboxState() throws Exception {
        codeStorage.add(entry("INBOX:1", "123456", 1_000_000L));

        HttpResponse<String> response = request("GET", "/health", Map.of());
        assertEquals(200, response.statusCode());
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("application/json"));
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(""));
        assertEquals("nosniff", response.headers().firstValue("X-Content-Type-Options").orElse(""));

        JsonNode body = json(response);
        assertTrue(body.path("ok").asBoolean());
        assertEquals("test@example.com", body.path("account").asText());
        assertEquals(1, body.path("codes").asInt());
        assertFalse(body.path("connected").asBoolean());
        assertTrue(body.path("lastSyncAt").isNull());
        assertTrue(body.path("error").isNull());
        assertEquals(0, body.path("folders").size());
        assertTrue(body.path("serverTime").asText()
                .matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z"));
    }

    @Test
    void codesFilterBySinceAndLimit() throws Exception {
        long now = 1_800_000_000_000L;
        codeStorage.add(entry("a", "111111", now - 60_000));
        codeStorage.add(entry("b", "222222", now - 5_000));

        JsonNode all = json(request("GET", "/codes", Map.of()));
        assertEquals(2, all.path("codes").size());
        assertEquals("222222", all.path("codes").get(0).path("code").asText());
        assertEquals("111111", all.path("codes").get(1).path("code").asText());
        JsonNode first = all.path("codes").get(0);
        assertEquals("b", first.path("id").asText());
        assertEquals("high", first.path("confidence").asText());
        assertEquals("noreply@example.com", first.path("fromAddress").asText());
        assertEquals("example.com", first.path("fromDomain").asText());
        assertEquals("example.com", first.path("domains").get(0).asText());
        assertEquals(now - 5_000, first.path("receivedAtMs").asLong());
        assertEquals("2027-01-15T07:59:55.000Z", first.path("receivedAt").asText());
        assertEquals("INBOX", first.path("folder").asText());
        assertEquals(1, first.path("uid").asLong());
        assertTrue(first.path("subject").isTextual());
        assertTrue(first.path("fromName").isTextual());

        String sinceIso = URLEncoder.encode(
                java.time.Instant.ofEpochMilli(now - 10_000).toString(), StandardCharsets.UTF_8);
        JsonNode fresh = json(request("GET", "/codes?since=" + sinceIso, Map.of()));
        assertEquals(1, fresh.path("codes").size());
        assertEquals("222222", fresh.path("codes").get(0).path("code").asText());

        JsonNode numericSince = json(request("GET", "/codes?since=" + (now - 10_000), Map.of()));
        assertEquals(1, numericSince.path("codes").size());

        JsonNode invalidSince = json(request("GET", "/codes?since=not-a-date", Map.of()));
        assertEquals(2, invalidSince.path("codes").size());

        JsonNode limited = json(request("GET", "/codes?limit=1", Map.of()));
        assertEquals(1, limited.path("codes").size());
        assertEquals("222222", limited.path("codes").get(0).path("code").asText());

        JsonNode badLimit = json(request("GET", "/codes?limit=abc", Map.of()));
        assertEquals(2, badLimit.path("codes").size());

        assertTrue(json(request("GET", "/codes", Map.of())).path("serverTime").asText()
                .matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z"));
    }

    @Test
    void corsAllowedOnlyForExtensionOrigins() throws Exception {
        HttpResponse<String> allowed = request("GET", "/health", Map.of("Origin", EXT_ORIGIN));
        assertEquals(EXT_ORIGIN, allowed.headers().firstValue("Access-Control-Allow-Origin").orElse(null));
        assertTrue(allowed.headers().firstValue("Vary").orElse("").contains("Origin"));

        HttpResponse<String> preflight = request("OPTIONS", "/codes", Map.of(
                "Origin", EXT_ORIGIN,
                "Access-Control-Request-Method", "GET",
                "Access-Control-Request-Headers", "x-api-token",
                "Access-Control-Request-Private-Network", "true"));
        assertEquals(204, preflight.statusCode());
        assertEquals(EXT_ORIGIN, preflight.headers().firstValue("Access-Control-Allow-Origin").orElse(null));
        assertTrue(preflight.headers().firstValue("Access-Control-Allow-Headers").orElse("")
                .toLowerCase().contains("x-api-token"));
        assertEquals("GET, OPTIONS", preflight.headers().firstValue("Access-Control-Allow-Methods").orElse(""));
        assertEquals("600", preflight.headers().firstValue("Access-Control-Max-Age").orElse(""));
        assertEquals("true", preflight.headers().firstValue("Access-Control-Allow-Private-Network").orElse(""));

        HttpResponse<String> noOriginPreflight = request("OPTIONS", "/codes", Map.of());
        assertEquals(204, noOriginPreflight.statusCode());

        HttpResponse<String> evil = request("GET", "/health", Map.of("Origin", "https://evil.example"));
        assertEquals(200, evil.statusCode());
        assertNull(evil.headers().firstValue("Access-Control-Allow-Origin").orElse(null));

        HttpResponse<String> evilPreflight = request("OPTIONS", "/codes", Map.of(
                "Origin", "https://evil.example",
                "Access-Control-Request-Method", "GET"));
        assertEquals(403, evilPreflight.statusCode());
        assertNull(evilPreflight.headers().firstValue("Access-Control-Allow-Origin").orElse(null));
        assertEquals("origin_not_allowed", json(evilPreflight).path("error").asText());
    }

    @Test
    void returns404And405WithJsonErrors() throws Exception {
        HttpResponse<String> notFound = request("GET", "/nope", Map.of());
        assertEquals(404, notFound.statusCode());
        assertTrue(notFound.headers().firstValue("Content-Type").orElse("").startsWith("application/json"));
        assertEquals("not_found", json(notFound).path("error").asText());

        HttpResponse<String> methodNotAllowed = request("POST", "/codes", Map.of());
        assertEquals(405, methodNotAllowed.statusCode());
        assertEquals("method_not_allowed", json(methodNotAllowed).path("error").asText());

        HttpResponse<String> postUnknown = request("POST", "/nope", Map.of());
        assertEquals(405, postUnknown.statusCode());
        assertEquals("method_not_allowed", json(postUnknown).path("error").asText());
    }
}
