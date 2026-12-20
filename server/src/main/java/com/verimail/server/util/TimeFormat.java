package com.verimail.server.util;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/**
 * Форматирует время так же, как это делал Node-сервер (new Date(ms).toISOString()):
 * всегда UTC с миллисекундами, например 2026-12-20T11:37:05.711Z.
 */
public final class TimeFormat {

    private static final DateTimeFormatter ISO_MS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private TimeFormat() {
    }

    public static String iso(long epochMs) {
        return ISO_MS.format(Instant.ofEpochMilli(epochMs));
    }

    public static String iso(Instant instant) {
        return instant == null ? null : ISO_MS.format(instant);
    }
}
