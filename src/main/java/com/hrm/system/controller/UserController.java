package com.hrm.system.controller;

import com.hrm.system.dto.ProbationDto;
import com.hrm.system.dto.UserDTO;
import com.hrm.system.model.User;
import com.hrm.system.service.ProbationService;
import com.hrm.system.service.UserService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/users")
public class UserController {
    @org.springframework.beans.factory.annotation.Autowired
    private com.hrm.system.security.AccessGuard accessGuard;

    @Autowired
    private com.hrm.system.security.RateLimiter rateLimiter;


    @Autowired
    private UserService userService;

    @Autowired
    private com.hrm.system.service.AuthService authService;

    @Autowired
    private ProbationService probationService;

    // ─── Create user ──────────────────────────────────────────────────────
    @PostMapping
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<UserDTO> createUser(@RequestBody User user) {
        if (user.getPassword() == null) {
            throw new RuntimeException("Password is null");
        }
        return new ResponseEntity<>(userService.createUser(user), HttpStatus.CREATED);
    }

    // ─── Get current logged-in user details & permissions ────────────────
    @GetMapping("/me")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN') or hasRole('EMPLOYEE')")
    public ResponseEntity<UserDTO> getMyUser(jakarta.servlet.http.HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        if (userId == null) {
            org.springframework.security.core.Authentication auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
            if (auth != null && auth.getPrincipal() instanceof com.hrm.system.security.CustomUserDetails customUser) {
                userId = customUser.getId();
            }
        }
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(userService.getUserById(userId));
    }

    // ─── Get all users ────────────────────────────────────────────────────
    @GetMapping
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<List<UserDTO>> getAllUsers() {
        return ResponseEntity.ok(userService.getAllUsers());
    }

    // ─── Get user by ID ───────────────────────────────────────────────────
    @GetMapping("/{id}")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<UserDTO> getUserById(@PathVariable Long id) {
        return ResponseEntity.ok(userService.getUserById(id));
    }

    // ─── Get user by email ────────────────────────────────────────────────
    @GetMapping("/email/{email}")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<UserDTO> getUserByEmail(@PathVariable String email) {
        return ResponseEntity.ok(userService.getUserByEmail(email));
    }

    // ─── Update user ──────────────────────────────────────────────────────
    @PutMapping("/{id}")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<UserDTO> updateUser(@PathVariable Long id, @RequestBody User user) {
        return ResponseEntity.ok(userService.updateUser(id, user));
    }

    // ─── Delete user ──────────────────────────────────────────────────────
    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<Map<String, String>> deleteUser(@PathVariable Long id) {
        userService.deleteUser(id);
        Map<String, String> response = new HashMap<>();
        response.put("message", "User deleted successfully");
        return ResponseEntity.ok(response);
    }

    // ─── Account actions (HR; only a Super Admin may act on a Super Admin) ─────────────────────────────────────
    @GetMapping("/{id}/delete-check")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<Map<String, Object>> deleteCheck(@PathVariable Long id) {
        return ResponseEntity.ok(userService.deleteCheck(id));
    }

    @PostMapping("/{id}/deactivate")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<UserDTO> deactivate(@PathVariable Long id) {
        return ResponseEntity.ok(userService.deactivateUser(id));
    }

    @PostMapping("/{id}/activate")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<UserDTO> activate(@PathVariable Long id) {
        return ResponseEntity.ok(userService.activateUser(id));
    }

    /** Sets a password chosen by HR; the person must change it at next sign-in. */
    @PostMapping("/{id}/set-password")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<Map<String, String>> setPassword(@PathVariable Long id, @RequestBody Map<String, String> body) {
        rateLimiter.consume("admin-set-password:" + accessGuard.currentUserId(), 20, java.time.Duration.ofHours(1));
        userService.setPasswordByAdmin(id, body.get("newPassword"));
        return ResponseEntity.ok(Map.of("message", "Password updated"));
    }

    /** Emails the person a reset code so they choose the new password themselves. */
    @PostMapping("/{id}/send-password-reset")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<Map<String, String>> sendPasswordReset(@PathVariable Long id,
                                                                 jakarta.servlet.http.HttpServletRequest request) {
        rateLimiter.consume("admin-reset-email:" + id, 5, java.time.Duration.ofHours(1));
        User user = userService.getManageableUser(id);
        String origin = request.getHeader("Origin");
        String resetPage = origin != null && com.hrm.system.config.SecurityConfig.ALLOWED_ORIGINS.contains(origin)
                ? origin + "/auth/reset-password?email=" + java.net.URLEncoder.encode(user.getEmail(), java.nio.charset.StandardCharsets.UTF_8)
                : null;
        try {
            authService.sendPasswordResetByAdmin(user, resetPage);
        } catch (org.springframework.web.server.ResponseStatusException e) {
            throw e;
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger(UserController.class).warn("Reset email to user {} failed: {}", id, e.getMessage());
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "The email could not be sent right now. Try again later, or set a temporary password instead.");
        }
        return ResponseEntity.ok(Map.of("sentTo", user.getEmail()));
    }

    // ─── Change password ──────────────────────────────────────────────────
    @PutMapping("/{id}/change-password")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN') or hasRole('EMPLOYEE')")
    public ResponseEntity<Map<String, String>> changePassword(
            @PathVariable Long id, @RequestBody Map<String, String> passwordRequest) {
        accessGuard.requireSelfOrPrivileged(id);
        rateLimiter.consume("change-password:" + id, 10, java.time.Duration.ofMinutes(15));
        userService.changePassword(id, passwordRequest.get("oldPassword"),
                passwordRequest.get("newPassword"));
        Map<String, String> response = new HashMap<>();
        response.put("message", "Password changed successfully");
        return ResponseEntity.ok(response);
    }

    // ─── Update own profile (name, email) ─────────────────────────────────
    @PutMapping("/{id}/update-profile")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN') or hasRole('EMPLOYEE')")
    public ResponseEntity<UserDTO> updateProfile(
            @PathVariable Long id,
            @RequestBody Map<String, String> profileRequest,
            jakarta.servlet.http.HttpServletRequest request) {
        
        Long loggedInUserId = (Long) request.getAttribute("userId");
        if (loggedInUserId == null || !loggedInUserId.equals(id)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        String newName = profileRequest.get("name");
        String newEmail = profileRequest.get("email");

        return ResponseEntity.ok(userService.updateProfile(id, newName, newEmail));
    }

    // ─── Get all users currently on probation ─────────────────────────────
    @GetMapping("/probation/active")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<List<UserDTO>> getUsersOnProbation() {
        return ResponseEntity.ok(userService.getUsersOnProbation());
    }

    // ─── Get users whose probation ended, pending HR confirmation ─────────
    @GetMapping("/probation/pending-confirmation")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<List<UserDTO>> getUsersPendingConfirmation() {
        return ResponseEntity.ok(userService.getUsersPendingProbationConfirmation());
    }

    // ─── HR confirms probation for an employee ────────────────────────────
    @PutMapping("/{userId}/probation/confirm")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<ProbationDto.Response> confirmProbation(
            @PathVariable Long userId,
            @RequestParam Long confirmedByAdminId) {
        return ResponseEntity.ok(probationService.confirmProbation(userId, confirmedByAdminId));
    }

    // ─── Toggle web check-in access per employee ──────────────────────────
    @PatchMapping("/{id}/web-checkin-access")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<UserDTO> setWebCheckInAccess(
            @PathVariable Long id,
            @RequestBody java.util.Map<String, Boolean> body) {
        Boolean allowed = body.get("allowed");
        if (allowed == null) {
            return ResponseEntity.badRequest().build();
        }
        return ResponseEntity.ok(userService.updateWebCheckInAccess(id, allowed));
    }

    // ─── Toggle outside / remote access per employee ──────────────────────
    @PatchMapping("/{id}/outside-access")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<UserDTO> setOutsideAccess(
            @PathVariable Long id,
            @RequestBody java.util.Map<String, Boolean> body) {
        Boolean allowed = body.get("allowed");
        if (allowed == null) {
            return ResponseEntity.badRequest().build();
        }
        return ResponseEntity.ok(userService.updateOutsideAccess(id, allowed));
    }
}