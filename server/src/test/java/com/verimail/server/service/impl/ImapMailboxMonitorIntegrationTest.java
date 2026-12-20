package com.verimail.server.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icegreen.greenmail.imap.ImapHostManager;
import com.icegreen.greenmail.store.MailFolder;
import com.icegreen.greenmail.user.GreenMailUser;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Properties;
import java.util.function.Predicate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Интеграционный тест с настоящим IMAP-сервером GreenMail (поддерживает IDLE).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ImapMailboxMonitorIntegrationTest {

    private static final String USER_EMAIL = "test@example.com";
    private static final String USER_PASSWORD = "secret";

    private static final GreenMail GREEN_MAIL;
    private static final GreenMailUser GREEN_MAIL_USER;
    private static final int IMAP_PORT;

    static {
        GREEN_MAIL = new GreenMail(new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_IMAP));
        GREEN_MAIL.start();
        IMAP_PORT = GREEN_MAIL.getImap().getPort();
        GREEN_MAIL_USER = GREEN_MAIL.setUser(USER_EMAIL, USER_EMAIL, USER_PASSWORD);
        try {
            ImapHostManager hostManager = GREEN_MAIL.getManagers().getImapHostManager();
            hostManager.createMailbox(GREEN_MAIL_USER, "Spam");

            GREEN_MAIL_USER.deliver(buildMessage(
                    "GitHub <noreply@github.com>",
                    "Код подтверждения GitHub",
                    "Ваш код подтверждения: 482913. Ссылка: https://github.com/settings"));

            MailFolder spam = hostManager.getFolder(GREEN_MAIL_USER, "Spam");
            spam.store(buildMessage(
                    "noreply@example.org",
                    "Your code",
                    "Your verification code is 135790"));
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("verimail.account", () -> USER_EMAIL);
        registry.add("verimail.password", () -> USER_PASSWORD);
        registry.add("verimail.api-token", () -> "");
        registry.add("verimail.imap.host", () -> "127.0.0.1");
        registry.add("verimail.imap.port", () -> IMAP_PORT);
        registry.add("verimail.imap.ssl", () -> "false");
        registry.add("verimail.imap.initial-lookback-minutes", () -> "15");
        registry.add("verimail.imap.idle-refresh-minutes", () -> "20");
    }

    @AfterAll
    static void stopGreenMail() {
        GREEN_MAIL.stop();
    }

    @LocalServerPort
    int port;

    @Autowired
    ObjectMapper objectMapper;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void receivesInitialMessagesAndLiveUpdatesViaIdle() throws Exception {
        // 1. Стартовая синхронизация: письма из INBOX и Spam, доставленные до запуска.
        JsonNode health = awaitJson("/health", node ->
                node.path("connected").asBoolean() && node.path("codes").asInt() >= 2, 20_000);
        assertTrue(health.path("ok").asBoolean());
        assertTrue(health.path("error").isNull(), "ошибка: " + health.path("error"));
        assertEquals(USER_EMAIL, health.path("account").asText());
        assertFalse(health.path("lastSyncAt").isNull());
        assertEquals(
                List.of("INBOX", "Spam"),
                toList(health.path("folders")));

        JsonNode codesAfterStart = getJson("/codes?limit=20");
        JsonNode githubEntry = findCode(codesAfterStart, "482913");
        assertNotNull(githubEntry, "код 482913 из INBOX должен быть найден: " + codesAfterStart);
        assertEquals("high", githubEntry.path("confidence").asText());
        assertEquals("noreply@github.com", githubEntry.path("fromAddress").asText());
        assertEquals("github.com", githubEntry.path("fromDomain").asText());
        assertEquals("INBOX", githubEntry.path("folder").asText());
        assertEquals("Код подтверждения GitHub", githubEntry.path("subject").asText());
        assertTrue(githubEntry.path("domains").toString().contains("github.com"));
        assertTrue(githubEntry.path("receivedAtMs").asLong() > 0);
        assertTrue(githubEntry.path("receivedAt").asText()
                .matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z"));

        JsonNode spamEntry = findCode(codesAfterStart, "135790");
        assertNotNull(spamEntry, "код 135790 из Spam должен быть найден");
        assertEquals("Spam", spamEntry.path("folder").asText());
        assertEquals("example.org", spamEntry.path("fromDomain").asText());

        // 2. Новые письма после запуска: должны прийти по IDLE, без опроса по таймеру.
        GREEN_MAIL_USER.deliver(buildMessage(
                "noreply@localhost",
                "Новый код",
                "Ваш код подтверждения: 738291"));
        MailFolder spam = GREEN_MAIL.getManagers().getImapHostManager()
                .getFolder(GREEN_MAIL_USER, "Spam");
        spam.store(buildMessage(
                "noreply@spam.example",
                "Spam code",
                "Your verification code is 246800"));

        JsonNode liveCodes = awaitJson("/codes?limit=20", node ->
                findCode(node, "738291") != null && findCode(node, "246800") != null, 10_000);
        assertEquals("INBOX", findCode(liveCodes, "738291").path("folder").asText());
        assertEquals("Spam", findCode(liveCodes, "246800").path("folder").asText());

        JsonNode liveHealth = getJson("/health");
        assertTrue(liveHealth.path("connected").asBoolean());
        assertTrue(liveHealth.path("error").isNull());
        assertTrue(liveHealth.path("codes").asInt() >= 4);
    }

    private static MimeMessage buildMessage(String from, String subject, String text) throws Exception {
        Session session = Session.getInstance(new Properties());
        MimeMessage message = new MimeMessage(session);
        message.setFrom(new InternetAddress(from));
        message.setRecipients(Message.RecipientType.TO, InternetAddress.parse(USER_EMAIL));
        message.setSubject(subject, "UTF-8");
        message.setText(text, "UTF-8");
        return message;
    }

    private JsonNode getJson(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .GET()
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), "ответ: " + response.body());
        return objectMapper.readTree(response.body());
    }

    private JsonNode awaitJson(String path, Predicate<JsonNode> condition, long timeoutMs)
            throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        JsonNode last = null;
        Exception lastError = null;
        while (System.currentTimeMillis() < deadline) {
            try {
                last = getJson(path);
                lastError = null;
                if (condition.test(last)) return last;
            } catch (Exception e) {
                lastError = e;
            }
            Thread.sleep(100);
        }
        throw new AssertionError(
                "Не дождались условия для " + path
                        + (last != null ? "; последний ответ: " + last : "")
                        + (lastError != null ? "; ошибка: " + lastError : ""));
    }

    private static JsonNode findCode(JsonNode response, String code) {
        for (JsonNode entry : response.path("codes")) {
            if (code.equals(entry.path("code").asText())) return entry;
        }
        return null;
    }

    private static List<String> toList(JsonNode array) {
        java.util.ArrayList<String> values = new java.util.ArrayList<>();
        array.forEach(node -> values.add(node.asText()));
        return values;
    }
}
