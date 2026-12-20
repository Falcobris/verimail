package com.verimail.server.service;

import com.verimail.server.model.MailboxStatus;

/**
 * Источник информации о состоянии чтения почтового ящика.
 */
public interface MailboxMonitor {

    MailboxStatus getStatus();
}
