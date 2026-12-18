package com.fruitmachine.backend.security.jwt;

import com.fruitmachine.backend.security.SecurityErrorHandler;
import com.fruitmachine.backend.security.user.CustomUserDetailsService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.web.filter.OncePerRequestFilter;

@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {
    private static final Pattern BEARER = Pattern.compile("(?i)^Bearer ([A-Za-z0-9_.-]+)$");
    private final JwtService tokens;
    private final CustomUserDetailsService users;
    private final SecurityErrorHandler errors;

    /** Issue #74: the public report form ignores credentials, so a stale token in a browser never blocks a customer. */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return path.startsWith("/api/v1/public/");
    }

    /** Issue #160: what a user who must change their password may still call. */
    static boolean allowedBeforePasswordChange(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        String method = request.getMethod();
        return ("GET".equals(method) && path.equals("/api/v1/auth/me"))
                || ("POST".equals(method) && (path.equals("/api/v1/auth/change-password") || path.equals("/api/v1/auth/logout")
                        || path.equals("/api/v1/auth/refresh")));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var headers = Collections.list(request.getHeaders("Authorization"));
        if (headers.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }
        try {
            var match = BEARER.matcher(headers.getFirst());
            if (headers.size() != 1 || !match.matches()) {
                throw new BadCredentialsException("Invalid Authorization header");
            }
            var claims = tokens.validateToken(match.group(1));
            var user = users.loadUserById(java.util.UUID.fromString(claims.getSubject()));
            if (!user.isEnabled() || !user.isAccountNonLocked()) {
                throw new BadCredentialsException("Account is unavailable");
            }
            // Issue #141: a password change signs out every access token issued before it.
            if (user.getPasswordChangedAt() != null && claims.getIssueTime().toInstant().isBefore(user.getPasswordChangedAt())) {
                throw new BadCredentialsException("Access token issued before the last password change");
            }
            user.eraseCredentials();
            var authentication = UsernamePasswordAuthenticationToken.authenticated(user, null, user.getAuthorities());
            authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(authentication);
            SecurityContextHolder.setContext(context);
            // Issue #160: a temporary password set by an Administrator is changed first.
            if (user.isMustChangePassword() && !allowedBeforePasswordChange(request)) {
                errors.passwordChangeRequired(request, response);
                return;
            }
        } catch (AuthenticationException ex) {
            SecurityContextHolder.clearContext();
            errors.entryPoint().commence(request, response, ex);
            return;
        }
        // Downstream failures are not token failures; let normal error handling process them.
        chain.doFilter(request, response);
    }
}
