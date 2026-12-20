package com.verimail.server.web.dto;

import java.util.List;

public record HealthResponse(
        boolean ok,
        String serverTime,
        int codes,
        boolean connected,
        String account,
        String lastSyncAt,
        String error,
        List<String> folders
) {
}
