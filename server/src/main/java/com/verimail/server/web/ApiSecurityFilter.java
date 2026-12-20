package com.verimail.server.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.verimail.server.config.VeriMailProperties;
import com.verimail.server.web.dto.ApiError;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Защита локального HTTP API:
 * CORS только для origin расширений, обработка OPTIONS, разрешён только GET,
 * необязательный API-токен в заголовке X-Api-Token.
 */
@Component
public class ApiSecurityFilter extends OncePerRequestFilter {

    private static final Pattern EXTENSION_ORIGIN =
            Pattern.compile("^(?:chrome-extension|moz-extension|safari-web-extension)://[A-Za-z0-9._-]+$");

    private final VeriMailProperties properties;
    private final ObjectMapper objectMapper;

    public ApiSecurityFilter(VeriMailProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");

        String origin = request.getHeader("Origin");
        boolean extensionOrigin = isExtensionOrigin(origin);
        applyCorsHeaders(request, response, origin, extensionOrigin);

        if (isPreflightRequest(request)) {
            handlePreflight(response, origin, extensionOrigin);
            return;
        }

        if (!"GET".equalsIgnoreCase(request.getMethod())) {
            writeError(response, HttpServletResponse.SC_METHOD_NOT_ALLOWED, "method_not_allowed");
            return;
        }

        if (!isAuthorized(request)) {
            writeError(response, HttpServletResponse.SC_UNAUTHORIZED, "unauthorized");
            return;
        }

        filterChain.doFilter(request, response);
    }

    private static boolean isExtensionOrigin(String origin) {
        return origin != null && EXTENSION_ORIGIN.matcher(origin).matches();
    }

    private static void applyCorsHeaders(
            HttpServletRequest request,
            HttpServletResponse response,
            String origin,
            boolean extensionOrigin
    ) {
        if (!extensionOrigin) return;

        response.setHeader("Access-Control-Allow-Origin", origin);
        response.setHeader("Vary", "Origin");
        response.setHeader("Access-Control-Allow-Methods", "GET, OPTIONS");
        response.setHeader("Access-Control-Allow-Headers", "Content-Type, X-Api-Token");
        response.setHeader("Access-Control-Max-Age", "600");
        if ("true".equalsIgnoreCase(request.getHeader("Access-Control-Request-Private-Network"))) {
            response.setHeader("Access-Control-Allow-Private-Network", "true");
        }
    }

    private static boolean isPreflightRequest(HttpServletRequest request) {
        return "OPTIONS".equalsIgnoreCase(request.getMethod());
    }

    private void handlePreflight(
            HttpServletResponse response,
            String origin,
            boolean extensionOrigin
    ) throws IOException {
        if (origin != null && !extensionOrigin) {
            writeError(response, HttpServletResponse.SC_FORBIDDEN, "origin_not_allowed");
            return;
        }
        response.setStatus(HttpServletResponse.SC_NO_CONTENT);
    }

    private boolean isAuthorized(HttpServletRequest request) {
        String token = properties.apiToken();
        if (token == null || token.isEmpty()) return true;
        return token.equals(request.getHeader("X-Api-Token"));
    }

    private void writeError(HttpServletResponse response, int status, String errorCode)
            throws IOException {
        response.setStatus(status);
        response.setContentType("application/json; charset=utf-8");
        byte[] body = objectMapper.writeValueAsBytes(new ApiError(errorCode));
        response.setContentLength(body.length);
        response.getOutputStream().write(body);
    }
}
