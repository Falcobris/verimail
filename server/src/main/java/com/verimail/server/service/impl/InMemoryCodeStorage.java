package com.verimail.server.service.impl;

import com.verimail.server.model.CodeEntry;
import com.verimail.server.service.CodeStorage;
import com.verimail.server.util.TimeFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Хранит последние найденные коды в памяти процесса.
 * Ничего не пишет на диск — коды живут только до перезапуска сервера.
 */
@Component
public class InMemoryCodeStorage implements CodeStorage {

    public static final int DEFAULT_MAX_CODES = 100;
    private static final int MAX_QUERY_LIMIT = 100;

    private final int maxCodes;
    private final List<CodeEntry> codes = new ArrayList<>();
    private final Set<String> ids = new HashSet<>();

    public InMemoryCodeStorage() {
        this(DEFAULT_MAX_CODES);
    }

    public InMemoryCodeStorage(int maxCodes) {
        this.maxCodes = maxCodes > 0 ? maxCodes : DEFAULT_MAX_CODES;
    }

    @Override
    public synchronized CodeEntry add(CodeEntry entry) {
        if (entry == null || entry.id() == null || entry.id().isBlank()
                || entry.code() == null || entry.code().isBlank()) {
            return null;
        }
        if (ids.contains(entry.id())) return null;

        CodeEntry normalized = normalize(entry);
        ids.add(normalized.id());
        codes.add(normalized);
        sortAndTrim();
        return normalized;
    }

    @Override
    public synchronized List<CodeEntry> findReceivedSince(Long sinceMs, int limit) {
        long cutoff = sinceMs == null ? Long.MIN_VALUE : sinceMs;
        int max = Math.min(Math.max(limit, 1), MAX_QUERY_LIMIT);

        return codes.stream()
                .filter(code -> code.receivedAtMs() >= cutoff)
                .sorted(Comparator.comparingLong(CodeEntry::receivedAtMs).reversed())
                .limit(max)
                .toList();
    }

    @Override
    public synchronized void clear() {
        codes.clear();
        ids.clear();
    }

    @Override
    public synchronized int size() {
        return codes.size();
    }

    private static CodeEntry normalize(CodeEntry entry) {
        long receivedAtMs = entry.receivedAtMs() > 0
                ? entry.receivedAtMs()
                : System.currentTimeMillis();
        String receivedAt = entry.receivedAt() == null || entry.receivedAt().isBlank()
                ? TimeFormat.iso(receivedAtMs)
                : entry.receivedAt();

        return new CodeEntry(
                entry.id(),
                entry.code(),
                entry.confidence() == null || entry.confidence().isBlank() ? "medium" : entry.confidence(),
                nullToEmpty(entry.subject()),
                nullToEmpty(entry.fromName()),
                nullToEmpty(entry.fromAddress()),
                nullToEmpty(entry.fromDomain()),
                entry.domains() == null ? List.of() : List.copyOf(entry.domains()),
                receivedAtMs,
                receivedAt,
                nullToEmpty(entry.folder()),
                entry.uid()
        );
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private void sortAndTrim() {
        codes.sort(Comparator.comparingLong(CodeEntry::receivedAtMs));
        while (codes.size() > maxCodes) {
            CodeEntry removed = codes.remove(0);
            ids.remove(removed.id());
        }
    }
}
