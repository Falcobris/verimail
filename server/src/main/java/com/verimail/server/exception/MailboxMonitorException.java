package com.verimail.server.exception;

/**
 * Внутренняя ошибка мониторинга почты с уже понятным пользователю сообщением.
 */
public class MailboxMonitorException extends RuntimeException {

    public MailboxMonitorException(String message) {
        super(message);
    }
}
