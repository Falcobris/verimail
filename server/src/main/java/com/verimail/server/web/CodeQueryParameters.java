package com.verimail.server.web;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Разбор query-параметров /codes: since (ISO-дата или epoch ms) и limit.
 */
final class CodeQueryParameters {

    private static final Pattern LEADING_INT = Pattern.compile("^\\s*([+-]?\\d+)");
    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 100;

    private CodeQueryParameters() {
    }

    static Long parseSince(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String value = raw.trim();
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ignored) {
            // пробуем ISO-формат
        }
        try {
            return Instant.parse(value).toEpochMilli();
        } catch (Exception ignored) {
            // пробуем с offset
        }
        try {
            return OffsetDateTime.parse(value).toInstant().toEpochMilli();
        } catch (Exception ignored) {
            // некорректная дата — фильтр не применяем
        }
        return null;
    }

    static int parseLimit(String raw) {
        if (raw == null || raw.isBlank()) return DEFAULT_LIMIT;
        Matcher matcher = LEADING_INT.matcher(raw);
        if (!matcher.find()) return DEFAULT_LIMIT;
        int parsed;
        try {
            parsed = Integer.parseInt(matcher.group(1));
        } catch (NumberFormatException error) {
            return DEFAULT_LIMIT;
        }
        if (parsed == 0) return DEFAULT_LIMIT;
        return Math.min(Math.max(parsed, 1), MAX_LIMIT);
    }
}
