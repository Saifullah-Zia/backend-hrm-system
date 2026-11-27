package com.hrm.system.controller;

import com.hrm.system.dto.EmployeeProfileDto;
import com.hrm.system.service.EmployeeProfileService;
import com.hrm.system.service.SalaryOtpService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

@RestController
@RequestMapping("/api/employee-profiles")
@RequiredArgsConstructor
public class EmployeeProfileController {

    private final EmployeeProfileService employeeProfileService;
    private final SalaryOtpService salaryOtpService;
    private final com.hrm.system.security.AccessGuard accessGuard;
    private final com.hrm.system.security.RateLimiter rateLimiter;

    @org.springframework.beans.factory.annotation.Value("${app.upload.avatars-dir:uploads/avatars/}")
    private String avatarUploadDir;

    private static final java.util.Set<String> PAGED_SORT_FIELDS =
            java.util.Set.of("id", "firstName", "lastName", "joiningDate", "createdAt", "updatedAt");
    private static final java.time.Duration SALARY_OTP_WINDOW = java.time.Duration.ofMinutes(15);

    private boolean checkRevealSalary(HttpServletRequest request) {
        String token = request.getHeader("X-Salary-Reveal-Token");
        Long adminUserId = (Long) request.getAttribute("userId");
        return salaryOtpService.isRevealTokenValid(token, adminUserId);
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN')")
    public ResponseEntity<List<EmployeeProfileDto>> getAll(HttpServletRequest request) {
        return ResponseEntity.ok(employeeProfileService.getAll(checkRevealSalary(request)));
    }

    @GetMapping("/paged")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN')")
    public ResponseEntity<Page<EmployeeProfileDto>> getPaged(
            @RequestParam(defaultValue = "0")    int page,
            @RequestParam(defaultValue = "10")   int size,
            @RequestParam(defaultValue = "firstName") String sortBy,
            @RequestParam(defaultValue = "asc")  String sortDir,
            @RequestParam(required = false)      String search,
            @RequestParam(required = false)      Long departmentId,
            HttpServletRequest request) {

        String sortField = PAGED_SORT_FIELDS.contains(sortBy) ? sortBy : "firstName";
        Sort sort = sortDir.equalsIgnoreCase("desc")
                ? Sort.by(sortField).descending()
                : Sort.by(sortField).ascending();

        Pageable pageable = com.hrm.system.util.PageLimits.of(page, size, sort);
        return ResponseEntity.ok(
                employeeProfileService.getPaged(search, departmentId, pageable, checkRevealSalary(request)));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN')")
    public ResponseEntity<EmployeeProfileDto> getById(
            @PathVariable Long id,
            HttpServletRequest request) {
        return ResponseEntity.ok(employeeProfileService.getById(id, checkRevealSalary(request)));
    }

    // get profile by user id — employees can see their own salary; admins need OTP for others
    @GetMapping("/user/{userId}")
    public ResponseEntity<EmployeeProfileDto> getByUserId(
            @PathVariable Long userId,
            HttpServletRequest request) {
        accessGuard.requireSelfOrPrivileged(userId);
        boolean revealSalary = checkRevealSalary(request);
        if (!revealSalary) {
            // Auto-reveal salary when the logged-in user is fetching their own profile
            try {
                Authentication auth = SecurityContextHolder.getContext().getAuthentication();
                if (auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof UserDetails ud) {
                    Long requestingUserId = (Long) request.getAttribute("userId");
                    if (requestingUserId != null && requestingUserId.equals(userId)) {
                        revealSalary = true;
                    }
                }
            } catch (Exception ignored) {}
        }
        return ResponseEntity.ok(employeeProfileService.getByUserId(userId, revealSalary));
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN')")
    public ResponseEntity<EmployeeProfileDto> create(
            @Valid @RequestBody EmployeeProfileDto dto) {
        return ResponseEntity.ok(employeeProfileService.create(dto));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN')")
    public ResponseEntity<EmployeeProfileDto> update(
            @PathVariable Long id,
            @Valid @RequestBody EmployeeProfileDto dto) {
        return ResponseEntity.ok(employeeProfileService.update(id, dto));
    }

    @GetMapping("/{id}/delete-check")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN')")
    public ResponseEntity<Map<String, Object>> deleteCheck(@PathVariable Long id) {
        return ResponseEntity.ok(employeeProfileService.deleteCheck(id));
    }

    @PatchMapping("/{id}/status")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN')")
    public ResponseEntity<EmployeeProfileDto> updateStatus(@PathVariable Long id, @RequestBody Map<String, String> body) {
        return ResponseEntity.ok(employeeProfileService.updateStatus(id, body.get("status")));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN')")
    public ResponseEntity<String> delete(@PathVariable Long id) {
        employeeProfileService.delete(id);
        return ResponseEntity.ok("Employee profile deleted successfully");
    }

    @GetMapping("/me")
    @PreAuthorize("hasAnyRole('EMPLOYEE', 'ADMIN', 'SUPERADMIN')")
    public ResponseEntity<EmployeeProfileDto> getMyProfile() {
        return ResponseEntity.ok(employeeProfileService.getMe());
    }

    // ── Avatar Upload & File Serving Endpoints ────────────────────────────────

    @PostMapping(value = "/me/avatar", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('EMPLOYEE', 'ADMIN', 'SUPERADMIN')")
    public ResponseEntity<EmployeeProfileDto> uploadMyAvatar(
            @RequestParam("file") org.springframework.web.multipart.MultipartFile file,
            HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        return ResponseEntity.ok(employeeProfileService.uploadAvatar(userId, userId, file));
    }

    @PostMapping(value = "/{userId}/avatar", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN')")
    public ResponseEntity<EmployeeProfileDto> uploadUserAvatar(
            @PathVariable Long userId,
            @RequestParam("file") org.springframework.web.multipart.MultipartFile file,
            HttpServletRequest request) {
        Long requestingUserId = (Long) request.getAttribute("userId");
        return ResponseEntity.ok(employeeProfileService.uploadAvatar(requestingUserId, userId, file));
    }

    @GetMapping("/avatars/{fileName}")
    public ResponseEntity<byte[]> serveAvatar(@PathVariable String fileName) throws java.io.IOException {
        // Path Traversal Security Check: sanitize fileName
        if (fileName == null || fileName.contains("..") || fileName.contains("/") || fileName.contains("\\")) {
            return ResponseEntity.badRequest().build();
        }
        String safeName = java.nio.file.Paths.get(fileName).getFileName().toString();
        if (!safeName.matches("^[a-zA-Z0-9_\\-]+\\.(jpg|jpeg|png|webp)$")) {
            return ResponseEntity.badRequest().build();
        }

        java.nio.file.Path filePath = java.nio.file.Paths.get(avatarUploadDir).resolve(safeName);
        if (!java.nio.file.Files.exists(filePath)) {
            return ResponseEntity.notFound().build();
        }

        byte[] data = java.nio.file.Files.readAllBytes(filePath);
        String mimeType = java.nio.file.Files.probeContentType(filePath);
        if (mimeType == null) {
            mimeType = safeName.endsWith(".png") ? "image/png" : "image/jpeg";
        }

        return ResponseEntity.ok()
                .contentType(org.springframework.http.MediaType.parseMediaType(mimeType))
                .header(org.springframework.http.HttpHeaders.CACHE_CONTROL, "public, max-age=86400")
                .body(data);
    }

    // ── Salary OTP endpoints ──────────────────────────────────────────────────

    /**
     * Sends a 6-digit OTP to the currently logged-in admin's email.
     * The admin must be ADMIN or SUPERADMIN.
     */
    @PostMapping("/salary-otp/request")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN')")
    public ResponseEntity<Map<String, String>> requestSalaryOtp(HttpServletRequest request) {
        Long adminUserId = (Long) request.getAttribute("userId");
        if (adminUserId == null) {
            return ResponseEntity.status(401).body(Map.of("error", "Unauthorized: user ID not found in token."));
        }
        rateLimiter.consume("salary-otp-send:" + adminUserId, 5, SALARY_OTP_WINDOW);
        try {
            salaryOtpService.generateAndSend(adminUserId);
            return ResponseEntity.ok(Map.of("message", "Verification code sent to your registered email."));
        } catch (Exception e) {
            return ResponseEntity.status(500).body(Map.of("error", "Failed to send the verification code. Please try again."));
        }
    }

    /**
     * Verifies the OTP code submitted by the admin.
     * Returns { "valid": true, "token": "..." } or { "valid": false, "error": "..." }.
     */
    @PostMapping("/salary-otp/verify")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPERADMIN')")
    public ResponseEntity<Map<String, Object>> verifySalaryOtp(
            @RequestBody Map<String, String> body,
            HttpServletRequest request) {
        Long adminUserId = (Long) request.getAttribute("userId");
        if (adminUserId == null) {
            return ResponseEntity.status(401).body(Map.of("valid", false, "error", "Unauthorized."));
        }
        String code = body.get("code");
        if (code == null || code.trim().isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("valid", false, "error", "Code is required."));
        }
        rateLimiter.consume("salary-otp-verify:" + adminUserId, 5, SALARY_OTP_WINDOW);
        boolean valid = salaryOtpService.verify(adminUserId, code);
        if (valid) {
            rateLimiter.clear("salary-otp-verify:" + adminUserId);
            String token = salaryOtpService.generateRevealToken(adminUserId);
            return ResponseEntity.ok(Map.of("valid", true, "token", token));
        } else {
            return ResponseEntity.ok(Map.of("valid", false, "error", "Invalid or expired code. Please try again."));
        }
    }
}