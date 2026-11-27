package com.hrm.system.service;

import com.hrm.system.dto.PositionDto;
import com.hrm.system.model.Department;
import com.hrm.system.model.EmployeeProfile;
import com.hrm.system.model.Position;
import com.hrm.system.repository.DepartmentRepository;
import com.hrm.system.repository.EmployeeProfileRepository;
import com.hrm.system.repository.PositionRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class PositionService {

    @Autowired
    private PositionRepository positionRepository;
    @Autowired
    private DepartmentRepository departmentRepository;
    @Autowired
    private EmployeeProfileRepository employeeProfileRepository;

    private PositionDto toDto(Position position, long employeeCount) {
        PositionDto dto = new PositionDto();
        dto.setId(position.getId());
        dto.setTitle(position.getTitle());
        dto.setDescription(position.getDescription());
        Department dept = position.getDepartment();
        dto.setDepartmentId(dept != null ? dept.getId() : null);
        dto.setDepartmentName(dept != null ? dept.getName() : null);
        dto.setEmployeeCount(employeeCount);
        dto.setCreatedAt(position.getCreatedAt());
        dto.setUpdatedAt(position.getUpdatedAt());
        dto.setCreatedBy(position.getCreatedBy());
        dto.setUpdatedBy(position.getUpdatedBy());
        return dto;
    }

    private Map<Long, Long> employeeCounts() {
        Map<Long, Long> counts = new HashMap<>();
        for (Object[] row : employeeProfileRepository.countByPosition()) {
            counts.put((Long) row[0], (Long) row[1]);
        }
        return counts;
    }

    private long employeeCount(Long positionId) {
        return employeeCounts().getOrDefault(positionId, 0L);
    }

    private Position find(Long id) {
        return positionRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Position not found"));
    }

    private static String clean(String s) {
        if (s == null) return null;
        String t = s.trim().replaceAll("\\s+", " ");
        return t.isEmpty() ? null : t;
    }

    /** Applies title, description and department from the form; null department means "no department". */
    private void apply(Position p, PositionDto dto, Long ownId) {
        String title = clean(dto.getTitle());
        if (title == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Position title is required");
        }
        boolean taken = ownId == null
                ? positionRepository.existsByTitleIgnoreCase(title)
                : positionRepository.existsByTitleIgnoreCaseAndIdNot(title, ownId);
        if (taken) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A position called \"" + title + "\" already exists.");
        }
        p.setTitle(title);
        p.setDescription(clean(dto.getDescription()));
        if (dto.getDepartmentId() != null) {
            Department dept = departmentRepository.findById(dto.getDepartmentId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "That department no longer exists"));
            p.setDepartment(dept);
        } else {
            p.setDepartment(null);
        }
    }

    @Transactional(readOnly = true)
    public List<PositionDto> getAllPosition() {
        Map<Long, Long> counts = employeeCounts();
        return positionRepository.findAllWithDepartment().stream()
                .map(p -> toDto(p, counts.getOrDefault(p.getId(), 0L)))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<PositionDto> getDepartmentById(Long departmentId) {
        Map<Long, Long> counts = employeeCounts();
        return positionRepository.findByDepartmentId(departmentId).stream()
                .map(p -> toDto(p, counts.getOrDefault(p.getId(), 0L)))
                .toList();
    }

    @Transactional(readOnly = true)
    public PositionDto getPositionById(Long id) {
        return toDto(find(id), employeeCount(id));
    }

    @Transactional
    public PositionDto createPosition(PositionDto dto) {
        Position position = new Position();
        apply(position, dto, null);
        return toDto(positionRepository.save(position), 0);
    }

    @Transactional
    public PositionDto UpdatePosition(Long id, PositionDto dto) {
        Position position = find(id);
        apply(position, dto, id);
        return toDto(positionRepository.save(position), employeeCount(id));
    }

    /** People who hold this position, for the "who has it" list. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> employees(Long positionId) {
        find(positionId);
        return employeeProfileRepository.findByPositionIdWithUser(positionId).stream().map(e -> {
            Map<String, Object> m = new LinkedHashMap<>();
            String name = ((e.getFirstName() == null ? "" : e.getFirstName()) + " "
                    + (e.getLastName() == null ? "" : e.getLastName())).trim();
            m.put("userId", e.getUser().getId());
            m.put("name", name.isEmpty() ? e.getUser().getName() : name);
            m.put("email", e.getUser().getEmail());
            m.put("department", e.getDepartment() != null ? e.getDepartment().getName() : null);
            m.put("employmentStatus", e.getEmploymentStatus() != null ? e.getEmploymentStatus().name() : null);
            return m;
        }).toList();
    }

    @Transactional
    public void deletePosition(Long id) {
        Position position = find(id);
        List<EmployeeProfile> assigned = employeeProfileRepository.findByPosition(position);
        if (!assigned.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    assigned.size() + (assigned.size() == 1 ? " employee still has" : " employees still have")
                            + " the position \"" + position.getTitle() + "\". Give them another position first.");
        }
        positionRepository.delete(position);
    }
}
