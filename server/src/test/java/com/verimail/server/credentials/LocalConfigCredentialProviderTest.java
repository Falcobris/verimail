package com.verimail.server.credentials;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.verimail.server.config.VeriMailProperties;
import com.verimail.server.exception.CredentialException;
import java.util.List;
import org.junit.jupiter.api.Test;

class LocalConfigCredentialProviderTest {

    private static VeriMailProperties properties(String account, String password) {
        return new VeriMailProperties(
                account,
                "",
                password,
                new VeriMailProperties.Imap(
                        "imap.yandex.ru", 993, true, List.of(), 15, 20, 15000),
                new VeriMailProperties.Monitor(true));
    }

    @Test
    void returnsPasswordFromLocalConfigAndStripsSpaces() {
        LocalConfigCredentialProvider provider =
                new LocalConfigCredentialProvider(properties("me@yandex.ru", "ABCD EFGH IJKL MNOP"));
        assertEquals("ABCDEFGHIJKLMNOP", provider.getPassword());
    }

    @Test
    void reportsMissingAccountWithHelpfulMessage() {
        LocalConfigCredentialProvider provider =
                new LocalConfigCredentialProvider(properties("  ", "secret"));

        CredentialException error = assertThrows(CredentialException.class, provider::getPassword);
        assertTrue(error.getMessage().contains("verimail.account"), error.getMessage());
        assertTrue(error.getMessage().contains("local_config/application.yml"), error.getMessage());
        assertTrue(error.getMessage().contains("local_config.example"), error.getMessage());
    }

    @Test
    void reportsMissingPasswordWithHelpfulMessage() {
        LocalConfigCredentialProvider provider =
                new LocalConfigCredentialProvider(properties("me@yandex.ru", "  "));

        CredentialException error = assertThrows(CredentialException.class, provider::getPassword);
        assertTrue(error.getMessage().contains("verimail.password"), error.getMessage());
        assertTrue(error.getMessage().contains("local_config/application.yml"), error.getMessage());
    }

    @Test
    void propertiesToStringDoesNotLeakSecrets() {
        String text = properties("me@yandex.ru", "super-secret").toString();
        assertFalse(text.contains("super-secret"), text);
        assertTrue(text.contains("verimail") || text.contains("VeriMailProperties"), text);
        assertTrue(text.contains("***"), text);
    }
}
