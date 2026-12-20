package com.verimail.server.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import com.verimail.server.model.CodeEntry;
import org.junit.jupiter.api.Test;

class InMemoryCodeStorageTest {

    private static CodeEntry entry(String id, String code, long receivedAtMs) {
        return new CodeEntry(
                id, code, "high", "Код", "GitHub", "noreply@example.com", "example.com",
                List.of("example.com"), receivedAtMs, null, "INBOX", 1L);
    }

    @Test
    void addsEntryAndReturnsItInList() {
        InMemoryCodeStorage store = new InMemoryCodeStorage();
        CodeEntry added = store.add(entry("INBOX:1", "123456", 1_000_000L));
        assertNotNull(added);
        assertEquals(1, store.size());
        assertEquals("123456", added.code());
        assertEquals("1970-01-01T00:16:40.000Z", added.receivedAt());

        List<CodeEntry> list = store.findReceivedSince(null, 20);
        assertEquals(1, list.size());
        assertEquals("INBOX:1", list.get(0).id());
    }

    @Test
    void ignoresDuplicatesById() {
        InMemoryCodeStorage store = new InMemoryCodeStorage();
        assertNotNull(store.add(entry("INBOX:1", "123456", 1000)));
        assertNull(store.add(entry("INBOX:1", "123456", 1000)));
        assertEquals(1, store.size());
    }

    @Test
    void sortsNewestFirstAndFiltersBySince() {
        InMemoryCodeStorage store = new InMemoryCodeStorage();
        store.add(entry("a", "111111", 1000));
        store.add(entry("b", "222222", 3000));
        store.add(entry("c", "333333", 2000));

        assertEquals(
                List.of("222222", "333333", "111111"),
                store.findReceivedSince(null, 20).stream().map(CodeEntry::code).toList());
        assertEquals(
                List.of("222222", "333333"),
                store.findReceivedSince(2000L, 20).stream().map(CodeEntry::code).toList());
        assertEquals(
                List.of("222222"),
                store.findReceivedSince(3000L, 20).stream().map(CodeEntry::code).toList());
        assertEquals(2, store.findReceivedSince(null, 2).size());
        assertEquals(1, store.findReceivedSince(null, 0).size());
        assertTrue(new InMemoryCodeStorage().findReceivedSince(null, 500).isEmpty());
    }

    @Test
    void limitsSizeAndRemovesOldIds() {
        InMemoryCodeStorage store = new InMemoryCodeStorage(2);
        store.add(entry("a", "111111", 1000));
        store.add(entry("b", "222222", 2000));
        store.add(entry("c", "333333", 3000));

        assertEquals(2, store.size());
        assertEquals(
                List.of("c", "b"),
                store.findReceivedSince(null, 20).stream().map(CodeEntry::id).toList());
        assertNotNull(store.add(entry("a", "111111", 4000)));
        assertTrue(store.findReceivedSince(null, 20).stream().anyMatch(saved -> saved.id().equals("a")));
    }

    @Test
    void clearEmptiesStore() {
        InMemoryCodeStorage store = new InMemoryCodeStorage();
        store.add(entry("INBOX:1", "123456", 1000));
        store.clear();
        assertEquals(0, store.size());
        assertTrue(store.findReceivedSince(null, 20).isEmpty());
    }
}
