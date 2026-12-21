package com.hrm.system.controller;

import com.hrm.system.config.AppTimeZone;
import com.hrm.system.model.User;
import com.hrm.system.repository.UserRepository;
import com.hrm.system.security.AccessGuard;
import com.hrm.system.security.RateLimiter;
import com.hrm.system.service.DailyAttendanceSummaryService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.LocalDate;
import java.util.Map;

/** Preview the daily attendance summary for any date, or email it to yourself. */
@RestController
public class DailySummaryController {

    private final DailyAttendanceSummaryService summaryService;
    private final AccessGuard accessGuard;
    private final UserRepository userRepository;
    private final RateLimiter rateLimiter;

    public DailySummaryController(DailyAttendanceSummaryService summaryService, AccessGuard accessGuard,
                                  UserRepository userRepository, RateLimiter rateLimiter) {
        this.summaryService = summaryService;
        this.accessGuard = accessGuard;
        this.userRepository = userRepository;
        this.rateLimiter = rateLimiter;
    }

    @GetMapping("/api/attendance/daily-summary")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<Map<String, Object>> preview(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return ResponseEntity.ok(summaryService.build(resolve(date)));
    }

    @PostMapping("/api/attendance/daily-summary/email-me")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<Map<String, String>> emailMe(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        Long userId = accessGuard.currentUserId();
        rateLimiter.consume("summary-email:" + userId, 10, Duration.ofHours(1));
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));
        LocalDate day = resolve(date);
        try {
            summaryService.emailTo(user, day);
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger(DailySummaryController.class)
                    .warn("Summary email to user {} failed: {}", userId, e.getMessage());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The email could not be sent right now. Please try again later.");
        }
        return ResponseEntity.ok(Map.of("sentTo", user.getEmail()));
    }

    /** Sends the report to every active Admin and Super Admin, exactly like the 9 AM email. */
    @PostMapping("/api/attendance/daily-summary/send-all")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<Map<String, Object>> sendAll(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        rateLimiter.consume("summary-send-all", 5, Duration.ofHours(1));
        java.util.List<String> to = summaryService.sendToAllNow(resolve(date));
        return ResponseEntity.ok(Map.of("recipients", to));
    }

    /** Who got the last automatic and manual email, and why any failed. */
    @GetMapping("/api/attendance/daily-summary/email-log")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<Map<String, Object>> emailLog() {
        return ResponseEntity.ok(summaryService.lastRuns());
    }

    /** Defaults to yesterday's shift; future dates make no sense. */
    private static LocalDate resolve(LocalDate date) {
        LocalDate today = LocalDate.now(AppTimeZone.PKT);
        LocalDate d = date == null ? today.minusDays(1) : date;
        if (d.isAfter(today)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose today or an earlier date");
        }
        return d;
    }
}
