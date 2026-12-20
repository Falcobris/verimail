package com.verimail.server.web;

import com.verimail.server.model.MailboxStatus;
import com.verimail.server.service.CodeStorage;
import com.verimail.server.service.MailboxMonitor;
import com.verimail.server.util.TimeFormat;
import com.verimail.server.web.dto.HealthResponse;
import java.time.Clock;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * GET /health — состояние сервера и подключения к почтовому ящику.
 */
@RestController
public class HealthController {

    private final CodeStorage codeStorage;
    private final MailboxMonitor mailboxMonitor;
    private final Clock clock;

    public HealthController(CodeStorage codeStorage, MailboxMonitor mailboxMonitor, Clock clock) {
        this.codeStorage = codeStorage;
        this.mailboxMonitor = mailboxMonitor;
        this.clock = clock;
    }

    @GetMapping(value = "/health", produces = MediaType.APPLICATION_JSON_VALUE)
    public HealthResponse health() {
        MailboxStatus status = mailboxMonitor.getStatus();
        return new HealthResponse(
                true,
                TimeFormat.iso(clock.instant()),
                codeStorage.size(),
                status.connected(),
                status.account(),
                status.lastSyncAt(),
                status.error(),
                status.folders()
        );
    }
}
