package com.fruitmachine.backend.user.service;

import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.UserSessionsEndedEvent;
import com.fruitmachine.backend.common.request.OptionQuery;
import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.security.user.AuthenticatedUser;
import com.fruitmachine.backend.user.dto.*;
import com.fruitmachine.backend.user.entity.User;
import com.fruitmachine.backend.user.entity.UserRole;
import com.fruitmachine.backend.user.enums.RoleName;
import com.fruitmachine.backend.user.enums.UserStatus;
import com.fruitmachine.backend.user.mapper.UserMapper;
import com.fruitmachine.backend.user.repository.*;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;
import com.fruitmachine.backend.security.permission.Permissions;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class UserService {
    private final UserRepository users;
    private final RoleRepository roles;
    private final UserRoleRepository memberships;
    private final UserStatusLockRepository statusLock;
    private final AccountCredentialPolicy credentials;
    private final PasswordEncoder encoder;
    private final UserMapper mapper;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final com.fruitmachine.backend.audit.service.AuditWriter auditWriter;

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_USER_READ)
    public UserPageResponse listUsers(int page, int size, UserStatus status, RoleName role) {
        if (page < 0 || size < 1 || size > 100) {
            throw new BadRequestException("Page must be nonnegative and size must be between 1 and 100");
        }
        var result = users.findFiltered(status, role == null ? null : role.name(),
                PageRequest.of(page, size, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id"))));
        Map<UUID, User> fetched = result.isEmpty() ? Map.of() : users.findAllWithRolesByIdIn(
                result.getContent().stream().map(User::getId).toList()).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));
        return new UserPageResponse(result.getContent().stream().map(user -> mapper.toResponse(fetched.get(user.getId()))).toList(),
                page, size, result.getTotalElements(), result.getTotalPages());
    }

    /** Issue #107: at most 20 users for a select box; role STAFF keeps those who can be assigned work orders. */
    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE_OR_USER_READ)
    public java.util.List<UserOptionResponse> options(RoleName role, String q, boolean includeInactive) {
        var ids = users.findOptionIds(OptionQuery.needle(q), role == null ? null : role.name(), role == RoleName.STAFF, includeInactive, OptionQuery.LIMIT);
        if (ids.isEmpty()) return java.util.List.of();
        Map<UUID, User> fetched = users.findAllWithRolesByIdIn(ids).stream().collect(Collectors.toMap(User::getId, Function.identity()));
        return ids.stream().map(fetched::get).map(u -> new UserOptionResponse(u.getId(), u.getFullName(), u.getEmail(),
                u.getRoles().stream().map(com.fruitmachine.backend.user.entity.Role::getName).sorted().toList())).toList();
    }

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_USER_READ)
    public UserResponse getUser(UUID id) {
        return mapper.toResponse(users.findWithRolesById(id).orElseThrow(() -> notFound()));
    }

    /** Issue #160 (BE-8): Vietnamese numbers only; spaces, dots and dashes removed first; stored as digits (a leading + kept). Blank clears it. */
    private static final java.util.regex.Pattern PHONE = java.util.regex.Pattern.compile("^(0|\\+84)\\d{9,10}$");

    static String phone(String raw) {
        if (raw == null) return null;
        String phone = raw.replaceAll("[\\s.-]", "");
        if (phone.isEmpty()) return null;
        if (!PHONE.matcher(phone).matches())
            throw BadRequestException.field("phone", com.fruitmachine.backend.common.error.ErrorCode.PATTERN, Map.of("example", "0901234567"),
                    "phone must be a Vietnamese number such as 0901234567 or +84901234567");
        return phone;
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_USER_WRITE)
    public UserResponse createStaff(CreateUserRequest request) {
        String email;
        try {
            email = credentials.normalizeEmail(request.email());
        } catch (IllegalArgumentException ex) {
            throw BadRequestException.field("email", com.fruitmachine.backend.common.error.ErrorCode.EMAIL, java.util.Map.of(), ex.getMessage());
        }
        try {
            credentials.validateNewPassword(request.password());
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException(com.fruitmachine.backend.common.error.ErrorCode.VALIDATION_FAILED, java.util.Map.of(), ex.getMessage(),
                    java.util.List.of(credentials.passwordError("password", ex.getMessage())));
        }
        if (users.existsByEmail(email)) {
            throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.DUPLICATE, java.util.Map.of("field", "email"), "Email is already in use");
        }
        var staff = roles.findByName(RoleName.STAFF).orElseThrow(() -> new IllegalStateException("Required STAFF role is missing"));
        User user = new User();
        user.setEmail(email);
        user.setPasswordHash(encoder.encode(request.password()));
        user.setFullName(request.fullName().strip());
        user.setPhone(phone(request.phone()));
        user.setStatus(UserStatus.ACTIVE);
        users.saveAndFlush(user);
        UserRole membership = new UserRole();
        membership.setUser(user);
        membership.setRole(staff);
        memberships.saveAndFlush(membership);
        user.getRoleMemberships().add(membership);
        auditWriter.write(com.fruitmachine.backend.audit.service.AuditActions.USER_CREATED, com.fruitmachine.backend.audit.service.AuditActions.USER, user.getId(), null,
                com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode().put("fullName", com.fruitmachine.backend.audit.service.AuditWriter.text(user.getFullName()))
                        .put("role", RoleName.STAFF.name()).put("status", user.getStatus().name()));
        changed(user.getId());
        return mapper.toResponse(user);
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_USER_WRITE)
    public UserResponse updateUser(UUID id, UpdateUserRequest request) {
        User user = users.findForUpdateById(id).orElseThrow(() -> notFound());
        String fullName = request.fullName().strip(), phone = phone(request.phone());
        var changes = new com.fruitmachine.backend.audit.service.AuditChanges().field("fullName", user.getFullName(), fullName).hidden("phone", user.getPhone(), phone);
        user.setFullName(fullName);
        user.setPhone(phone);
        users.flush();
        changes.write(auditWriter, com.fruitmachine.backend.audit.service.AuditActions.USER_UPDATED, com.fruitmachine.backend.audit.service.AuditActions.USER, id, null);
        changed(id);
        return mapper.toResponse(user);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    @PreAuthorize(Permissions.HAS_USER_WRITE)
    public UserResponse updateStatus(UUID id, UpdateUserStatusRequest request) {
        // Read actor from trusted security context, not a caller-provided UUID; suitable for future audit events.
        var principal = (AuthenticatedUser) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        statusLock.acquire();
        var actor = users.findWithRolesById(principal.getId()).orElseThrow(() -> new AccessDeniedException("Access denied"));
        if (actor.getStatus() != UserStatus.ACTIVE) {
            throw new AccessDeniedException("Access denied");
        }
        User user = users.findForUpdateById(id).orElseThrow(() -> notFound());
        if (request.status() != UserStatus.ACTIVE) {
            if (id.equals(principal.getId())) {
                throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.SELF_STATUS_CHANGE, java.util.Map.of(), "You cannot disable or lock your own account");
            }
            if (user.getStatus() == UserStatus.ACTIVE
                    && user.getRoles().stream().anyMatch(role -> role.getName().equals(RoleName.ADMIN.name()))
                    && users.countByStatusAndRoleMemberships_Role_Name(UserStatus.ACTIVE, RoleName.ADMIN.name()) <= 1) {
                throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.LAST_ADMIN, java.util.Map.of(), "The last active administrator cannot be disabled or locked");
            }
        }
        var changes = new com.fruitmachine.backend.audit.service.AuditChanges().field("status", user.getStatus(), request.status());
        user.setStatus(request.status());
        users.flush();
        changes.write(auditWriter, com.fruitmachine.backend.audit.service.AuditActions.USER_STATUS_CHANGED, com.fruitmachine.backend.audit.service.AuditActions.USER, id, null);
        changed(id);
        if (request.status() != UserStatus.ACTIVE) events.publishEvent(new UserSessionsEndedEvent(id));
        return mapper.toResponse(user);
    }

    /** Issue #189: open user screens reload. */
    private void changed(UUID userId) {
        events.publishEvent(DataChangedEvent.of(RealtimeTopic.USER, userId, null));
    }

    private ResourceNotFoundException notFound() {
        return new ResourceNotFoundException("User not found");
    }
}
