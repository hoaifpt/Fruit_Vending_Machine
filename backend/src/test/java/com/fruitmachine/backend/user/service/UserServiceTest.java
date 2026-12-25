package com.fruitmachine.backend.user.service;

import com.fruitmachine.backend.realtime.event.UserSessionsEndedEvent;
import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.config.properties.PasswordPolicyProperties;
import com.fruitmachine.backend.support.UnitMocks;
import com.fruitmachine.backend.user.dto.CreateUserRequest;
import com.fruitmachine.backend.user.dto.UpdateUserStatusRequest;
import com.fruitmachine.backend.user.entity.Role;
import com.fruitmachine.backend.user.entity.User;
import com.fruitmachine.backend.user.entity.UserRole;
import com.fruitmachine.backend.user.enums.RoleName;
import com.fruitmachine.backend.user.enums.UserStatus;
import com.fruitmachine.backend.user.mapper.UserMapper;
import com.fruitmachine.backend.user.repository.RoleRepository;
import com.fruitmachine.backend.user.repository.UserRepository;
import com.fruitmachine.backend.user.repository.UserRoleRepository;
import jakarta.validation.Validation;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** createStaff, updateStatus and the phone rule without Spring and without a database. */
class UserServiceTest {
    static final String PASSWORD = "Staff-passphrase-1";
    static final BCryptPasswordEncoder ENCODER = new BCryptPasswordEncoder(4);
    final UserRepository users = mock(UserRepository.class);
    final RoleRepository roles = mock(RoleRepository.class);
    final UserRoleRepository memberships = mock(UserRoleRepository.class);
    final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    final UserService service = UnitMocks.build(UserService.class, users, roles, memberships, ENCODER, new UserMapper(), events,
            new AccountCredentialPolicy(Validation.buildDefaultValidatorFactory().getValidator(), new PasswordPolicyProperties(12)));

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    static Role role(RoleName name) {
        var role = UnitMocks.withId(new Role(), UUID.randomUUID());
        role.setName(name.name());
        return role;
    }

    User user(RoleName role, UserStatus status) {
        var user = UnitMocks.withId(new User(), UUID.randomUUID());
        user.setStatus(status);
        var membership = new UserRole();
        membership.setUser(user);
        membership.setRole(role(role));
        user.getRoleMemberships().add(membership);
        when(users.findWithRolesById(user.getId())).thenReturn(Optional.of(user));
        when(users.findForUpdateById(user.getId())).thenReturn(Optional.of(user));
        return user;
    }

    // ---- createStaff ----

    @Test
    void aStaffAccountIsActiveWithAHashedPasswordAndCleanFields() {
        when(roles.findByName(RoleName.STAFF)).thenReturn(Optional.of(role(RoleName.STAFF)));
        var created = service.createStaff(new CreateUserRequest(" New.Staff@Example.com ", PASSWORD, "  Nguyễn An ", "090 123.45-67"));
        assertThat(created.email()).isEqualTo("new.staff@example.com");
        assertThat(created.fullName()).isEqualTo("Nguyễn An");
        assertThat(created.phone()).isEqualTo("0901234567");
        assertThat(created.status()).isEqualTo(UserStatus.ACTIVE);
        assertThat(created.roles()).containsExactly("STAFF");
        var saved = org.mockito.ArgumentCaptor.forClass(User.class);
        verify(users).saveAndFlush(saved.capture());
        assertThat(ENCODER.matches(PASSWORD, saved.getValue().getPasswordHash())).isTrue();
    }

    @Test
    void anEmailInUseIsAConflict() {
        when(users.existsByEmail("staff@example.com")).thenReturn(true);
        assertThatThrownBy(() -> service.createStaff(new CreateUserRequest("STAFF@example.com", PASSWORD, "An", null))).isInstanceOf(ConflictException.class);
        verify(users, never()).saveAndFlush(any());
    }

    @ParameterizedTest
    @CsvSource({"not-an-email, Staff-passphrase-1", "staff@example.com, Eleven-char"})
    void aBadEmailOrAShortPasswordIsRefused(String email, String password) {
        assertThatThrownBy(() -> service.createStaff(new CreateUserRequest(email, password, "An", null))).isInstanceOf(BadRequestException.class);
        verify(users, never()).saveAndFlush(any());
    }

    @Test
    void withoutTheStaffRoleNothingIsCreated() {
        assertThatThrownBy(() -> service.createStaff(new CreateUserRequest("staff@example.com", PASSWORD, "An", null))).isInstanceOf(IllegalStateException.class);
        verify(users, never()).saveAndFlush(any());
    }

    @ParameterizedTest
    @CsvSource(value = {"0901234567|0901234567", "+84 901 234 567|+84901234567", "02812345678|02812345678", "' '|NULL", "NULL|NULL"}, delimiter = '|', nullValues = "NULL")
    void aVietnamesePhoneIsStoredAsDigits(String typed, String stored) {
        assertThat(UserService.phone(typed)).isEqualTo(stored);
    }

    @ParameterizedTest
    @ValueSource(strings = {"090123456", "090123456789", "84901234567", "+1 202 555 0100", "09012345ab"})
    void anotherPhoneIsRefused(String typed) {
        assertThatThrownBy(() -> UserService.phone(typed)).isInstanceOf(BadRequestException.class);
    }

    // ---- updateStatus ----

    User signedInAdmin() {
        var admin = user(RoleName.ADMIN, UserStatus.ACTIVE);
        UnitMocks.signIn(UnitMocks.principal(admin.getId(), UserStatus.ACTIVE, "ROLE_ADMIN"));
        return admin;
    }

    @ParameterizedTest
    @EnumSource(value = UserStatus.class, names = {"INACTIVE", "LOCKED"})
    void stoppingAStaffAccountEndsItsSessions(UserStatus status) {
        signedInAdmin();
        var staff = user(RoleName.STAFF, UserStatus.ACTIVE);
        assertThat(service.updateStatus(staff.getId(), new UpdateUserStatusRequest(status)).status()).isEqualTo(status);
        verify(events).publishEvent(new UserSessionsEndedEvent(staff.getId()));
    }

    @Test
    void reactivatingAnAccountEndsNoSession() {
        signedInAdmin();
        var staff = user(RoleName.STAFF, UserStatus.LOCKED);
        assertThat(service.updateStatus(staff.getId(), new UpdateUserStatusRequest(UserStatus.ACTIVE)).status()).isEqualTo(UserStatus.ACTIVE);
        verify(events, never()).publishEvent(new UserSessionsEndedEvent(staff.getId()));
    }

    @Test
    void nobodyStopsTheirOwnAccount() {
        var admin = signedInAdmin();
        assertThatThrownBy(() -> service.updateStatus(admin.getId(), new UpdateUserStatusRequest(UserStatus.LOCKED))).isInstanceOf(ConflictException.class);
        assertThat(admin.getStatus()).isEqualTo(UserStatus.ACTIVE);
    }

    @ParameterizedTest
    @CsvSource({"1, false", "2, true"})
    void theLastActiveAdministratorStays(long activeAdmins, boolean allowed) {
        signedInAdmin();
        var other = user(RoleName.ADMIN, UserStatus.ACTIVE);
        when(users.countByStatusAndRoleMemberships_Role_Name(UserStatus.ACTIVE, "ADMIN")).thenReturn(activeAdmins);
        var request = new UpdateUserStatusRequest(UserStatus.INACTIVE);
        if (allowed) assertThat(service.updateStatus(other.getId(), request).status()).isEqualTo(UserStatus.INACTIVE);
        else {
            assertThatThrownBy(() -> service.updateStatus(other.getId(), request)).isInstanceOf(ConflictException.class);
            assertThat(other.getStatus()).isEqualTo(UserStatus.ACTIVE);
        }
    }

    @Test
    void anAdministratorStoppedMeanwhileMayNotChangeAnybody() {
        signedInAdmin().setStatus(UserStatus.INACTIVE);
        var staff = user(RoleName.STAFF, UserStatus.ACTIVE);
        assertThatThrownBy(() -> service.updateStatus(staff.getId(), new UpdateUserStatusRequest(UserStatus.LOCKED))).isInstanceOf(AccessDeniedException.class);
        assertThat(staff.getStatus()).isEqualTo(UserStatus.ACTIVE);
    }

    @Test
    void anUnknownAccountIsNotFound() {
        signedInAdmin();
        assertThatThrownBy(() -> service.updateStatus(UUID.randomUUID(), new UpdateUserStatusRequest(UserStatus.LOCKED))).isInstanceOf(ResourceNotFoundException.class);
    }
}
