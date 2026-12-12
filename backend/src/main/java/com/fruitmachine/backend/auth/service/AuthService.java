package com.fruitmachine.backend.auth.service;

import com.fruitmachine.backend.auth.dto.CurrentUserResponse;
import com.fruitmachine.backend.auth.dto.LoginRequest;
import com.fruitmachine.backend.auth.dto.LoginResponse;
import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.security.jwt.JwtService;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.security.user.AuthenticatedUser;
import com.fruitmachine.backend.user.entity.Permission;
import com.fruitmachine.backend.user.entity.Role;
import com.fruitmachine.backend.user.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AuthService {
    private final AuthenticationManager authenticationManager;
    private final JwtService tokens;
    private final UserRepository users;

    public LoginResponse login(LoginRequest request) {
        if (request.password().getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new BadRequestException("Password must not exceed 72 UTF-8 bytes");
        }
        var authentication = authenticationManager.authenticate(
                UsernamePasswordAuthenticationToken.unauthenticated(request.email(), request.password()));
        var user = (AuthenticatedUser) authentication.getPrincipal();
        return new LoginResponse(tokens.generateToken(user), "Bearer", tokens.expirationSeconds());
    }

    /** Issue #104: the caller's profile, roles and permissions, read from the database (never from the JWT claims). */
    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.IS_USER)
    public CurrentUserResponse me() {
        var principal = (AuthenticatedUser) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        var user = users.findWithAuthoritiesById(principal.getId())
                .orElseThrow(() -> new BadCredentialsException("Account is unavailable"));
        return new CurrentUserResponse(user.getId(), user.getEmail(), user.getFullName(),
                user.getRoles().stream().map(Role::getName).sorted().toList(),
                user.getRoles().stream().flatMap(role -> role.getPermissions().stream()).map(Permission::getCode).distinct().sorted().toList());
    }
}
