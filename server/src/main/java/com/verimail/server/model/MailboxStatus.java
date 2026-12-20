package com.verimail.server.model;

import java.util.List;

/**
 * Текущее состояние чтения почты (для /health и настроек расширения).
 */
public record MailboxStatus(
        boolean connected,
        String account,
        String lastSyncAt,
        String error,
        List<String> folders
) {
}
