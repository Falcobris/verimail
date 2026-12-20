package com.verimail.server.web.dto;

/**
 * Единый формат ошибки HTTP API: {"error":"..."}.
 */
public record ApiError(String error) {
}
