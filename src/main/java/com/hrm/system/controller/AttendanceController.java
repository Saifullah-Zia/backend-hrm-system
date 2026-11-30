package com.hrm.system.controller;

import com.hrm.system.dto.AttendanceDto;
import com.hrm.system.dto.ManualAttendanceRequestDto;
import com.hrm.system.model.User;
import com.hrm.system.repository.UserRepository;
import com.hrm.system.service.AttendanceService;
import jakarta.persistence.EntityNotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/attendance")
public class AttendanceController {

    private final AttendanceService attendanceService;
    private final UserRepository userRepository;

    public AttendanceController(AttendanceService attendanceService, UserRepository userRepository) {
        this.attendanceService = attendanceService;
        this.userRepository = userRepository;
    }

    @PostMapping
    public ResponseEntity<?> create(@RequestBody AttendanceDto dto) {
        try {
            return ResponseEntity.status(HttpStatus.CREATED).body(attendanceService.save(dto));
        } catch (EntityNotFoundException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(e.getMessage());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(e.getMessage());
        }
    }

    /**
     * Employee checks in — server stamps the current PKT time.
     * Employee never sends a time, so no manipulation possible.
     * POST /api/attendance/checkin?userId=5
     */
    @PostMapping("/checkin")
    public ResponseEntity<?> checkIn(@RequestParam Long userId) {
        try {
            return ResponseEntity.status(HttpStatus.CREATED)
                    .body(attendanceService.checkIn(userId));
        } catch (EntityNotFoundException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(e.getMessage());
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(e.getMessage());
        }
    }

    /**
     * Employee checks out — server stamps the current PKT time.
     * POST /api/attendance/checkout?userId=5
     */
    @PostMapping("/checkout")
    public ResponseEntity<?> checkOut(@RequestParam Long userId) {
        try {
            return ResponseEntity.ok(attendanceService.checkOut(userId));
        } catch (EntityNotFoundException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(e.getMessage());
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(e.getMessage());
        }
    }

    /**
     * Admin only — full edit of any record.
     * PUT /api/attendance/{id}
     */
    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN')")
    public ResponseEntity<?> update(@PathVariable Long id,
                                    @RequestBody AttendanceDto dto,
                                    Authentication auth) {
        try {
            return ResponseEntity.ok(attendanceService.adminUpdate(id, dto, auth));
        } catch (EntityNotFoundException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(e.getMessage());
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(e.getMessage());
        }
    }

    @GetMapping("/range")
    public ResponseEntity<List<AttendanceDto>> getAttendanceRange(
            @RequestParam @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate start,
            @RequestParam @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate end) {
        return ResponseEntity.ok(attendanceService.getRange(start, end));
    }

    @GetMapping("/paged")
    public ResponseEntity<AttendanceDto.PageResponse> getAllPaginated(
            @RequestParam(defaultValue = "0")    int page,
            @RequestParam(defaultValue = "10")   int size,
            @RequestParam(defaultValue = "date") String sortBy,
            @RequestParam(defaultValue = "desc") String sortDir) {
        return ResponseEntity.ok(attendanceService.getAllPaginated(page, size, sortBy, sortDir));
    }

    @GetMapping("/user/{userId}/paged")
    public ResponseEntity<?> getUserPaginated(
            @PathVariable Long userId,
            @RequestParam(defaultValue = "0")    int page,
            @RequestParam(defaultValue = "10")   int size,
            @RequestParam(defaultValue = "date") String sortBy,
            @RequestParam(defaultValue = "desc") String sortDir,
            Authentication auth,
            HttpServletRequest request) {
        try {
            boolean isAdmin = auth.getAuthorities().stream()
                    .anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN") || a.getAuthority().equals("ROLE_SUPERADMIN"));

            if (!isAdmin) {
                Object requestUserId = request.getAttribute("userId");
                if (requestUserId == null || !requestUserId.equals(userId)) {
                    return ResponseEntity.status(HttpStatus.FORBIDDEN)
                            .body("You can only view your own attendance");
                }
            }

            return ResponseEntity.ok(attendanceService.getUserPaginated(userId, page, size, sortBy, sortDir));
        } catch (EntityNotFoundException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(e.getMessage());
        }
    }

    @GetMapping("/{id}")
    public ResponseEntity<?> getAttendanceById(@PathVariable Long id) {
        try {
            return ResponseEntity.ok(attendanceService.getById(id));
        } catch (EntityNotFoundException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(e.getMessage());
        }
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN')")
    public ResponseEntity<?> delete(@PathVariable Long id) {
        try {
            attendanceService.delete(id);
            return ResponseEntity.noContent().build();
        } catch (EntityNotFoundException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(e.getMessage());
        }
    }

    /**
     * Admin only — manually trigger absence marking for yesterday's shift date.
     * Useful for testing without waiting for the 2:30 AM scheduled job.
     * POST /api/attendance/mark-absent-yesterday
     */
    @PostMapping("/mark-absent-yesterday")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN')")
    public ResponseEntity<String> triggerMarkAbsent() {
        attendanceService.markAllAbsentForYesterday();
        return ResponseEntity.ok("Absent marking completed for yesterday's shift date");
    }

    /**
     * Move the times of many records on one shift date at once.
     * Body: { date, minutes, ids, dryRun }. dryRun=true only previews.
     */
    @PostMapping("/bulk-adjust")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN')")
    public ResponseEntity<?> bulkAdjust(@RequestBody java.util.Map<String, Object> body) {
        try {
            java.time.LocalDate date = java.time.LocalDate.parse(String.valueOf(body.get("date")));
            int minutes = ((Number) body.getOrDefault("minutes", 0)).intValue();
            boolean dryRun = Boolean.TRUE.equals(body.get("dryRun"));
            java.util.List<Long> ids = new java.util.ArrayList<>();
            if (body.get("ids") instanceof java.util.List<?> list) {
                for (Object o : list) if (o instanceof Number n) ids.add(n.longValue());
            }
            return ResponseEntity.ok(attendanceService.bulkAdjustTimes(date, ids, minutes, dryRun));
        } catch (java.time.format.DateTimeParseException | ClassCastException e) {
            return ResponseEntity.badRequest().body("Send a date (yyyy-mm-dd) and a number of minutes.");
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
    }

    @PostMapping("/mark-manual")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN')")
    public ResponseEntity<?> markManualAttendance(@RequestBody ManualAttendanceRequestDto request) {
        try {
            return ResponseEntity.ok(attendanceService.markAttendanceForDateRange(
                    request.getStartDate(), request.getEndDate(), request.getUserIds()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(e.getMessage());
        }
    }
}