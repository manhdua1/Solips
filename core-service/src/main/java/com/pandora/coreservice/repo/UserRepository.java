package com.pandora.coreservice.repo;

import com.pandora.coreservice.entity.Role;
import com.pandora.coreservice.entity.User;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface UserRepository extends JpaRepository<User, UUID> {

    Optional<User> findByUsername(String username);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<User> findForUpdateById(UUID id);

    @Lock(LockModeType.PESSIMISTIC_READ)
    Optional<User> findForReferenceById(UUID id);

    interface SessionState {
        Role getRole();
        boolean getEnabled();
        long getSessionVersion();
    }

    @Query("""
            SELECT u.role AS role, u.enabled AS enabled, u.sessionVersion AS sessionVersion
            FROM User u WHERE u.id = :id
            """)
    Optional<SessionState> findSessionById(@Param("id") UUID id);

    boolean existsByUsername(String username);

    boolean existsByEmployeeId(UUID employeeId);

    boolean existsByEmployeeIdAndIdNot(UUID employeeId, UUID id);
}
