package com.verimail.server.mail;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.verimail.server.exception.CredentialException;
import jakarta.mail.AuthenticationFailedException;
import java.net.ConnectException;
import java.net.UnknownHostException;
import org.junit.jupiter.api.Test;

class FriendlyErrorsTest {

    @Test
    void mapsAuthenticationFailure() {
        String message = FriendlyErrors.message(new AuthenticationFailedException("AUTHENTICATIONFAILED"));
        assertTrue(message.contains("пароль приложения"), message);
        assertTrue(message.contains("IMAP"), message);
    }

    @Test
    void mapsUnknownHost() {
        String message = FriendlyErrors.message(new UnknownHostException("imap.yandex.ru"));
        assertTrue(message.contains("Не удалось найти сервер"), message);
    }

    @Test
    void mapsConnectionProblems() {
        String message = FriendlyErrors.message(new ConnectException("Connection refused"));
        assertTrue(message.contains("Нет соединения"), message);
    }

    @Test
    void passesThroughCredentialErrors() {
        String message = FriendlyErrors.message(new CredentialException("Не задан пароль приложения"));
        assertTrue(message.contains("Не задан пароль приложения"), message);
    }
}
