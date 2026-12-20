package com.verimail.server.credentials;

import com.verimail.server.exception.CredentialException;

/**
 * Источник пароля приложения для IMAP (по умолчанию — local_config/application.yml).
 */
public interface CredentialProvider {

    /**
     * @return пароль приложения из локальной конфигурации
     * @throws CredentialException если пароль недоступен (с понятным пользователю сообщением)
     */
    String getPassword();
}
