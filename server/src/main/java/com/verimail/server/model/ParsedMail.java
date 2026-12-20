package com.verimail.server.model;

import java.util.List;

/**
 * Текстовые данные письма, необходимые для извлечения кода.
 */
public record ParsedMail(
        String subject,
        String fromName,
        String fromAddress,
        List<String> replyAddresses,
        String text,
        String html
) {
}
