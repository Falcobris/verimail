package com.verimail.server.mail;

import com.verimail.server.exception.CredentialException;
import jakarta.mail.AuthenticationFailedException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Locale;

/**
 * Превращает технические ошибки IMAP в понятные сообщения на русском.
 */
public final class FriendlyErrors {

    private FriendlyErrors() {
    }

    public static String message(Throwable error) {
        if (error == null) return "Неизвестная ошибка";

        if (error instanceof CredentialException) {
            return error.getMessage();
        }

        String text = allMessages(error).toLowerCase(Locale.ROOT);

        if (error instanceof AuthenticationFailedException
                || text.contains("authenticationfailed")
                || text.contains("authentication failed")
                || text.contains("invalid credentials")
                || text.contains("login failed")
                || text.contains("loginfailed")) {
            return "Яндекс не принял логин или пароль. Проверьте verimail.account и verimail.password "
                    + "(пароль приложения) в local_config/application.yml и доступ по IMAP "
                    + "в настройках Яндекс Почты.";
        }

        if (error instanceof UnknownHostException || text.contains("unknownhost")) {
            return "Не удалось найти сервер imap.yandex.ru. Проверьте подключение к интернету.";
        }

        if (error instanceof ConnectException
                || error instanceof SocketTimeoutException
                || text.contains("connection")
                || text.contains("timed out")
                || text.contains("timeout")
                || text.contains("eof")
                || text.contains("broken pipe")
                || text.contains("socket")
                || text.contains("connect")) {
            return "Нет соединения с IMAP-сервером Яндекса. Повторю попытку автоматически.";
        }

        if (text.contains("folder not found")
                || text.contains("nonexistent")
                || text.contains("mailbox does not exist")
                || text.contains("folder doesn't exist")) {
            return "Папка почты не найдена. Проверьте verimail.imap.folders в application.yml.";
        }

        String message = error.getMessage();
        if (message != null && !message.isBlank()) return message;
        return error.getClass().getSimpleName();
    }

    private static String allMessages(Throwable error) {
        StringBuilder builder = new StringBuilder();
        Throwable current = error;
        int depth = 0;
        while (current != null && depth < 8) {
            builder.append(current.getClass().getSimpleName()).append(' ');
            if (current.getMessage() != null) {
                builder.append(current.getMessage()).append(' ');
            }
            current = current.getCause();
            depth++;
        }
        return builder.toString();
    }
}
