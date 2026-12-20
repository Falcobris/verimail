package com.verimail.server.service;

import com.verimail.server.model.CodeEntry;
import java.util.List;

/**
 * Хранилище найденных кодов подтверждения.
 */
public interface CodeStorage {

    /**
     * Добавляет код. Возвращает сохранённую запись или null, если это дубликат/невалидная запись.
     */
    CodeEntry add(CodeEntry entry);

    /**
     * Коды, полученные не раньше sinceMs (null — без ограничения), от новых к старым.
     */
    List<CodeEntry> findReceivedSince(Long sinceMs, int limit);

    int size();

    /** Очистка хранилища (используется в тестах и при обслуживании). */
    void clear();
}
