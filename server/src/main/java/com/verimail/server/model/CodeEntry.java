package com.verimail.server.model;

import java.util.List;

/**
 * Найденный код подтверждения, готовый к отдаче в HTTP API.
 * Имена полей соответствуют JSON-контракту расширения.
 */
public record CodeEntry(
        String id,
        String code,
        String confidence,
        String subject,
        String fromName,
        String fromAddress,
        String fromDomain,
        List<String> domains,
        long receivedAtMs,
        String receivedAt,
        String folder,
        Long uid
) {
}
