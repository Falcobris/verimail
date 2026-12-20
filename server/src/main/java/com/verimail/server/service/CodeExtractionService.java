package com.verimail.server.service;

import com.verimail.server.model.ExtractedCode;
import java.util.List;

/**
 * Извлекает код подтверждения и домены из данных письма.
 */
public interface CodeExtractionService {

    /**
     * @return лучший код или null, если код не найден
     */
    ExtractedCode extract(String subject, String text, String html);

    /**
     * Домены отправителя/ответа и ссылок из письма — для сопоставления с сайтом.
     */
    List<String> extractDomains(List<String> addresses, String text, String html);
}
