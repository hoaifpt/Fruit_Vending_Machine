package com.fruitmachine.backend.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fruitmachine.backend.common.response.ApiErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class SecurityErrorHandler {
    private final ObjectMapper mapper;

    public AuthenticationEntryPoint entryPoint() {
        return (request, response, exception) -> {
            // Issue #200: the one cause of a 401 that is told, so the browser can say why it was signed out.
            if (exception instanceof com.fruitmachine.backend.security.jwt.SessionReplacedException)
                write(request, response, HttpStatus.UNAUTHORIZED, com.fruitmachine.backend.common.error.ErrorCode.SESSION_REPLACED,
                        "SESSION_REPLACED: the account signed in elsewhere; sign in again");
            else write(request, response, HttpStatus.UNAUTHORIZED, "Authentication required or access token invalid");
        };
    }

    public AccessDeniedHandler accessDeniedHandler() {
        return (request, response, exception) -> write(request, response, HttpStatus.FORBIDDEN, "Access denied");
    }

    /** Issue #160: 403 PASSWORD_CHANGE_REQUIRED for a user with a temporary password. */
    public void passwordChangeRequired(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setStatus(HttpStatus.FORBIDDEN.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader("Cache-Control", "no-store");
        mapper.writeValue(response.getOutputStream(), ApiErrorResponse.of(403, HttpStatus.FORBIDDEN.getReasonPhrase(),
                com.fruitmachine.backend.common.error.ErrorCode.PASSWORD_CHANGE_REQUIRED,
                "PASSWORD_CHANGE_REQUIRED: change the temporary password first (POST /api/v1/auth/change-password)", request.getRequestURI()));
    }

    private void write(HttpServletRequest request, HttpServletResponse response, HttpStatus status,
            String message) throws IOException {
        write(request, response, status, com.fruitmachine.backend.common.error.ErrorCodes.forStatus(status.value()), message);
    }

    private void write(HttpServletRequest request, HttpServletResponse response, HttpStatus status,
            com.fruitmachine.backend.common.error.ErrorCode code, String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader("Cache-Control", "no-store");
        if (status == HttpStatus.UNAUTHORIZED) {
            response.setHeader("WWW-Authenticate", "Bearer");
        }
        mapper.writeValue(response.getOutputStream(), ApiErrorResponse.of(status.value(),
                status.getReasonPhrase(), code, message, request.getRequestURI()));
    }
}
