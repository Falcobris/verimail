package com.verimail.server.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Настройки из application.yml (секция verimail).
 */
@ConfigurationProperties(prefix = "verimail")
public record VeriMailProperties(
        String account,
        String apiToken,
        String password,
        Imap imap,
        Monitor monitor
) {
    public VeriMailProperties {
        account = account == null ? "" : account.trim();
        if (apiToken == null) apiToken = "";
        if (password == null) password = "";
        if (monitor == null) monitor = new Monitor(true);
    }

    @Override
    public String toString() {
        return "VeriMailProperties[account=" + account
                + ", apiToken=" + (apiToken.isEmpty() ? "" : "***")
                + ", password=" + (password.isEmpty() ? "" : "***")
                + ", imap=" + imap
                + ", monitor=" + monitor
                + "]";
    }

    public record Imap(
            String host,
            int port,
            boolean ssl,
            List<String> folders,
            int initialLookbackMinutes,
            int idleRefreshMinutes,
            int connectTimeoutMs
    ) {
        public Imap {
            if (host == null || host.isBlank()) host = "imap.yandex.ru";
            if (port <= 0) port = 993;
            if (folders == null) folders = List.of();
            if (initialLookbackMinutes <= 0) initialLookbackMinutes = 15;
            if (idleRefreshMinutes <= 0) idleRefreshMinutes = 20;
            if (connectTimeoutMs <= 0) connectTimeoutMs = 15000;
        }
    }

    public record Monitor(boolean enabled) {
    }
}
