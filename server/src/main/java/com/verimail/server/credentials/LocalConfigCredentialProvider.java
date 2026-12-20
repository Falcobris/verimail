package com.verimail.server.credentials;

import com.verimail.server.config.VeriMailProperties;
import com.verimail.server.exception.CredentialException;
import org.springframework.stereotype.Component;

/**
 * Берёт логин и пароль приложения из локальной конфигурации
 * (local_config/application.yml, свойства verimail.account и verimail.password).
 * Keychain и внешние утилиты не используются.
 */
@Component
public class LocalConfigCredentialProvider implements CredentialProvider {

    private final VeriMailProperties properties;

    public LocalConfigCredentialProvider(VeriMailProperties properties) {
        this.properties = properties;
    }

    @Override
    public String getPassword() {
        String account = properties.account();
        if (account == null || account.isBlank()) {
            throw new CredentialException(
                    "Не настроен адрес почты: укажите verimail.account в local_config/application.yml "
                            + "(пример — local_config.example/application.yml).");
        }

        String password = properties.password();
        if (password == null || password.isBlank()) {
            throw new CredentialException(
                    "Не задан пароль приложения: укажите verimail.password в local_config/application.yml "
                            + "(пример — local_config.example/application.yml).");
        }

        // Яндекс может показывать пароль приложения группами по 4 символа — пробелы убираем.
        return password.replaceAll("\\s+", "");
    }
}
