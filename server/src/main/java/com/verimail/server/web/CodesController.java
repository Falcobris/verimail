package com.verimail.server.web;

import com.verimail.server.service.CodeStorage;
import com.verimail.server.util.TimeFormat;
import com.verimail.server.web.dto.CodesResponse;
import java.time.Clock;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * GET /codes — свежие коды подтверждения, найденные в почте.
 */
@RestController
public class CodesController {

    private final CodeStorage codeStorage;
    private final Clock clock;

    public CodesController(CodeStorage codeStorage, Clock clock) {
        this.codeStorage = codeStorage;
        this.clock = clock;
    }

    @GetMapping(value = "/codes", produces = MediaType.APPLICATION_JSON_VALUE)
    public CodesResponse codes(
            @RequestParam(name = "since", required = false) String since,
            @RequestParam(name = "limit", required = false) String limit
    ) {
        return new CodesResponse(
                TimeFormat.iso(clock.instant()),
                codeStorage.findReceivedSince(
                        CodeQueryParameters.parseSince(since),
                        CodeQueryParameters.parseLimit(limit))
        );
    }
}
