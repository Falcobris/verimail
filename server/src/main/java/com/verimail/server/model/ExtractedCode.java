package com.verimail.server.model;

import java.util.List;

/**
 * Результат извлечения кода подтверждения из письма.
 */
public record ExtractedCode(String code, String confidence, List<Candidate> candidates) {

    public record Candidate(String code, int score) {
    }
}
