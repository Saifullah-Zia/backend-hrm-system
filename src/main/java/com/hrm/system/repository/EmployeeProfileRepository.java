package com.hrm.system.repository;
import com.hrm.system.model.EmployeeProfile;
import com.hrm.system.model.Position;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;


import java.util.List;
import java.util.Optional;
public interface EmployeeProfileRepository extends JpaRepository<EmployeeProfile, Long> {
    List<EmployeeProfile> findByPosition(Position position);

    /** [positionId, count] for every position that has at least one employee. */
    @Query("SELECT e.position.id, COUNT(e) FROM EmployeeProfile e WHERE e.position IS NOT NULL GROUP BY e.position.id")
    List<Object[]> countByPosition();

    @Query("SELECT e FROM EmployeeProfile e JOIN FETCH e.user LEFT JOIN FETCH e.department WHERE e.position.id = :positionId ORDER BY LOWER(e.firstName), LOWER(e.lastName)")
    List<EmployeeProfile> findByPositionIdWithUser(@Param("positionId") Long positionId);
    Optional<EmployeeProfile> findByUserId(Long userId);
    List<EmployeeProfile> findByEmployeeCodeIgnoreCase(String employeeCode);
    Optional<EmployeeProfile> findByBiometricPersonId(Integer biometricPersonId);
    long countByBiometricPersonIdIsNotNull();


    @Query("SELECT DISTINCT e FROM EmployeeProfile e JOIN FETCH e.user")
    List<EmployeeProfile> findAllWithUsers();

    /** Every profile with its department and position, for the User Management list. */
    @Query("SELECT e FROM EmployeeProfile e JOIN FETCH e.user LEFT JOIN FETCH e.department LEFT JOIN FETCH e.position")
    List<EmployeeProfile> findAllWithDepartmentAndPosition();

    @Query("SELECT e FROM EmployeeProfile e JOIN FETCH e.user WHERE e.id = :id")
    Optional<EmployeeProfile> findByIdWithUser(@Param("id") Long id);

    @Query("""
    SELECT DISTINCT e FROM EmployeeProfile e
    JOIN FETCH e.user
    WHERE (:search IS NULL
           OR LOWER(e.firstName) LIKE :search
           OR LOWER(e.lastName)  LIKE :search
           OR LOWER(e.user.email) LIKE :search)
      AND (:departmentId IS NULL OR e.department.id = :departmentId)
    """)
    Page<EmployeeProfile> findAllPaged(
            @Param("search")       String search,
            @Param("departmentId") Long departmentId,
            Pageable pageable);

}