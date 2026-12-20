package com.verimail.server.web.dto;

import com.verimail.server.model.CodeEntry;
import java.util.List;

public record CodesResponse(String serverTime, List<CodeEntry> codes) {
}
