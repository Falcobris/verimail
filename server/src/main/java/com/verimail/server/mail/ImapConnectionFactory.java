package com.verimail.server.mail;

import com.verimail.server.config.VeriMailProperties;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Store;
import java.time.Duration;
import java.util.Properties;
import org.springframework.stereotype.Component;

/**
 * Создаёт подключение к IMAP-серверу по настройкам verimail.imap.
 *
 * Таймаут чтения равен интервалу перезапуска IDLE: по нему блокирующий
 * {@code IMAPFolder.idle(true)} завершается, соединение пересоздаётся и IDLE
 * запускается заново (сервер может закрыть долгий IDLE сам).
 */
@Component
public class ImapConnectionFactory {

    private static final long MIN_IDLE_TIMEOUT_MS = 60_000L;

    private final VeriMailProperties properties;

    public ImapConnectionFactory(VeriMailProperties properties) {
        this.properties = properties;
    }

    public Store connect(String password) throws MessagingException {
        String protocol = protocolName();
        Session session = Session.getInstance(sessionProperties(protocol));
        session.setDebug(false);

        Store store = session.getStore(protocol);
        store.connect(
                properties.imap().host(),
                properties.imap().port(),
                properties.account(),
                password
        );
        return store;
    }

    private String protocolName() {
        return properties.imap().ssl() ? "imaps" : "imap";
    }

    private Properties sessionProperties(String protocol) {
        String prefix = "mail." + protocol + ".";
        long idleTimeoutMs = Math.max(
                MIN_IDLE_TIMEOUT_MS,
                Duration.ofMinutes(properties.imap().idleRefreshMinutes()).toMillis()
        );

        Properties sessionProperties = new Properties();
        sessionProperties.put("mail.store.protocol", protocol);
        sessionProperties.put(prefix + "host", properties.imap().host());
        sessionProperties.put(prefix + "port", String.valueOf(properties.imap().port()));
        sessionProperties.put(
                prefix + "connectiontimeout",
                String.valueOf(properties.imap().connectTimeoutMs()));
        sessionProperties.put(prefix + "timeout", String.valueOf(idleTimeoutMs));
        sessionProperties.put(
                prefix + "writetimeout",
                String.valueOf(properties.imap().connectTimeoutMs()));
        if (properties.imap().ssl()) {
            sessionProperties.put(prefix + "ssl.enable", "true");
            sessionProperties.put(prefix + "ssl.checkserveridentity", "true");
        }
        return sessionProperties;
    }
}
