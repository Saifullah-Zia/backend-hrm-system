package com.hrm.system.repository;
import com.hrm.system.model.Position;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import java.util.List;
public interface PositionRepository extends JpaRepository<Position, Long> {
    List<Position> findByDepartmentId(Long departmentId);

    @Query("SELECT p FROM Position p LEFT JOIN FETCH p.department ORDER BY LOWER(p.title)")
    List<Position> findAllWithDepartment();

    boolean existsByTitleIgnoreCase(String title);

    boolean existsByTitleIgnoreCaseAndIdNot(String title, Long id);
}
