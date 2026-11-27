package com.hrm.system.repository;

import com.hrm.system.model.ProbationStatus;
import com.hrm.system.model.Role;
import com.hrm.system.model.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByEmail(String email);
    Optional<User> findByEmailIgnoreCase(String email);
    boolean existsByEmailIgnoreCase(String email);
    boolean existsByEmailIgnoreCaseAndIdNot(String email, Long id);
    Optional<User> findByName(String name);
    List<User> findByRole(Role role);
    List<User> findByProbationStatus(ProbationStatus probationStatus);
    List<User> findByProbationStatusAndProbationNotificationSent(
            ProbationStatus probationStatus, boolean notificationSent);

    // REMOVED findByUsername — User has no username field

    // Presence heartbeat: only writes if not stamped since :threshold (throttle)
    @Modifying
    @Transactional
    @Query("""
        UPDATE User u SET u.lastSeenAt = :now
        WHERE LOWER(u.email) = LOWER(:email)
          AND (u.lastSeenAt IS NULL OR u.lastSeenAt < :threshold)
    """)
    int touchLastSeen(@Param("email") String email,
                      @Param("now") LocalDateTime now,
                      @Param("threshold") LocalDateTime threshold);

    List<User> findByLastSeenAtAfterOrderByLastSeenAtDesc(LocalDateTime since);
}