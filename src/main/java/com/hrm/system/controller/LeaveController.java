package com.hrm.system.controller;

import com.hrm.system.dto.LeaveBalanceDto;
import com.hrm.system.dto.LeaveDto;
import com.hrm.system.service.LeaveBalanceService;
import com.hrm.system.service.LeaveService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/leave")
public class LeaveController {
    @org.springframework.beans.factory.annotation.Autowired
    private com.hrm.system.security.AccessGuard accessGuard;


    @Autowired
    private LeaveService leaveService;

    @Autowired
    private LeaveBalanceService leaveBalanceService;

    // ── Apply ────────────────────────────────────────────────────────────────
    @PostMapping
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN') or hasRole('EMPLOYEE')")
    public ResponseEntity<LeaveDto> applyLeave(@RequestBody LeaveDto dto) {
        accessGuard.requireSelfOrPrivileged(dto.getUserId());
        return new ResponseEntity<>(leaveService.applyLeave(dto), HttpStatus.CREATED);
    }

    // ── Get all ──────────────────────────────────────────────────────────────
    @GetMapping
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<List<LeaveDto>> getAllLeave() {
        return ResponseEntity.ok(leaveService.getAllLeaves());
    }

    // ── Leave calendar: who is on leave between two dates ────────────────────
    @Autowired
    private com.hrm.system.service.LeaveCalendarService leaveCalendarService;

    @GetMapping("/calendar")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<java.util.Map<String, Object>> calendar(
            @RequestParam @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate from,
            @RequestParam @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate to,
            @RequestParam(defaultValue = "true") boolean includePending) {
        return ResponseEntity.ok(leaveCalendarService.calendar(from, to, includePending));
    }

    // ── Get by ID ────────────────────────────────────────────────────────────
    @GetMapping("/{id}")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN') or hasRole('EMPLOYEE')")
    public ResponseEntity<LeaveDto> getLeaveById(@PathVariable Long id) {
        LeaveDto leave = leaveService.getLeaveById(id);
        accessGuard.requireSelfOrPrivileged(leave.getUserId());
        return ResponseEntity.ok(leave);
    }

    // ── Get by user ──────────────────────────────────────────────────────────
    @GetMapping("/user/{userId}")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN') or hasRole('EMPLOYEE')")
    public ResponseEntity<List<LeaveDto>> getLeaveByUserId(@PathVariable Long userId) {
        accessGuard.requireSelfOrPrivileged(userId);
        return ResponseEntity.ok(leaveService.getLeaveByUserID(userId));
    }

    // ── Get by status ────────────────────────────────────────────────────────
    @GetMapping("/status/{status}")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<List<LeaveDto>> getLeaveByStatus(@PathVariable String status) {
        return ResponseEntity.ok(leaveService.getLeaveByStatus(status));
    }

    // ── Approve ──────────────────────────────────────────────────────────────
    @PutMapping("/{id}/approve")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<LeaveDto> approveLeave(@PathVariable Long id) {
        return ResponseEntity.ok(leaveService.approveLeave(id));
    }

    // ── Reject ───────────────────────────────────────────────────────────────
    @PutMapping("/{id}/reject")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<LeaveDto> rejectLeave(@PathVariable Long id) {
        return ResponseEntity.ok(leaveService.rejectLeave(id));
    }

    // ── Update ───────────────────────────────────────────────────────────────
    @PutMapping("/{id}")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN') or hasRole('EMPLOYEE')")
    public ResponseEntity<LeaveDto> updateLeave(@PathVariable Long id, @RequestBody LeaveDto dto) {
        accessGuard.requireSelfOrPrivileged(leaveService.getLeaveById(id).getUserId());
        return ResponseEntity.ok(leaveService.updateLeave(id, dto));
    }

    // ── Delete ───────────────────────────────────────────────────────────────
    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN') or hasRole('EMPLOYEE')")
    public ResponseEntity<String> deleteLeave(@PathVariable Long id) {
        accessGuard.requireSelfOrPrivileged(leaveService.getLeaveById(id).getUserId());
        leaveService.deleteLeave(id);
        return ResponseEntity.ok("Leave request withdrawn successfully.");
    }

    @GetMapping("/requests/paged")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<Page<LeaveDto>> getRequestsPaged(
            @RequestParam(defaultValue = "0")  int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(required = false)    String status) {

        Pageable pageable = com.hrm.system.util.PageLimits.of(page, size, Sort.by("startDate").descending());
        return ResponseEntity.ok(leaveService.getPagedRequests(status, pageable));
    }

    // Shortcut: my balances (pass userId as query param)
    // Example: GET /api/leave/my-balance?userId=5
    @GetMapping("/my-balance")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN') or hasRole('EMPLOYEE')")
    public ResponseEntity<Page<LeaveBalanceDto>> getMyBalance(
            @RequestParam Long userId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ResponseEntity.ok(leaveBalanceService.getBalancesForUser(userId, page, size));
    }
}