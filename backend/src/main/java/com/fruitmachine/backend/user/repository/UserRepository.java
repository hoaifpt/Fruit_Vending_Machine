package com.fruitmachine.backend.user.repository;

import org.springframework.data.domain.Limit;
import com.fruitmachine.backend.user.entity.User;
import java.util.Optional;
import java.util.UUID;
import java.util.Collection;
import java.util.List;
import com.fruitmachine.backend.user.enums.UserStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserRepository extends JpaRepository<User, UUID> {
    Optional<User> findByEmail(String email);

    boolean existsByEmail(String email);

    boolean existsByRoleMemberships_Role_Name(String roleName);

    @EntityGraph(attributePaths = "roleMemberships.role")
    Optional<User> findWithRolesByEmail(String email);

    @EntityGraph(attributePaths = "roleMemberships.role")
    Optional<User> findWithRolesById(UUID id);

    /** Authentication: user, roles and every role's permissions in one SQL statement (Sets, so no MultipleBagFetchException). */
    @EntityGraph(attributePaths = "roleMemberships.role.permissionGrants.permission")
    @Query("select u from User u where u.email = :email")
    Optional<User> findWithAuthoritiesByEmail(@Param("email") String email);

    @EntityGraph(attributePaths = "roleMemberships.role.permissionGrants.permission")
    @Query("select u from User u where u.id = :id")
    Optional<User> findWithAuthoritiesById(@Param("id") UUID id);

    // Page roots first: fetching a collection in this query would paginate in memory.
    @Query("""
            select u from User u
            where (:status is null or u.status = :status)
              and (:role is null or exists (
                select m from UserRole m where m.user = u and m.role.name = :role))
            """)
    Page<User> findFiltered(@Param("status") UserStatus status, @Param("role") String role, Pageable pageable);

    @EntityGraph(attributePaths = "roleMemberships.role")
    @Query("select u from User u where u.id in :ids")
    List<User> findAllWithRolesByIdIn(@Param("ids") Collection<UUID> ids);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.id = :id")
    Optional<User> findForUpdateById(@Param("id") UUID id);

    /**
     * Issue #200: logins of one account take turns. NO KEY UPDATE: a refresh that holds a token row may still insert the next one (its foreign key
     * locks this row FOR KEY SHARE), so the two never wait for each other.
     */
    @Query(value = "SELECT id FROM users WHERE id = :id FOR NO KEY UPDATE", nativeQuery = true)
    UUID lockForLogin(@Param("id") UUID id);

    long countByStatusAndRoleMemberships_Role_Name(UserStatus status, String roleName);

    /**
     * Issue #107: choices by name or email, ids first (a collection fetch cannot be limited in the database). {@code executorsOnly}: holders
     * of WORK_ORDER_EXECUTE, who can be assigned work orders.
     */
    @Query("""
            select u.id from User u
            where (:includeInactive = true or u.status = com.fruitmachine.backend.user.enums.UserStatus.ACTIVE)
              and (:role is null or exists (select 1 from UserRole m where m.user = u and m.role.name = :role))
              and (:executorsOnly = false or exists (select 1 from UserRole m join m.role.permissionGrants g where m.user = u and g.permission.code = 'WORK_ORDER_EXECUTE'))
              and (locate(:needle, lower(u.fullName)) > 0 or locate(:needle, lower(u.email)) > 0) order by u.fullName, u.email""")
    List<UUID> findOptionIds(@Param("needle") String needle, @Param("role") String role, @Param("executorsOnly") boolean executorsOnly,
            @Param("includeInactive") boolean includeInactive, Limit limit);
}
