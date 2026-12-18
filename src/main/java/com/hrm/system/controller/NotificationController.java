package com.hrm.system.controller;

import com.hrm.system.dto.NotificationDto;
import com.hrm.system.model.User;
import com.hrm.system.repository.UserRepository;
import com.hrm.system.service.NotificationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/notifications")
public class NotificationController {

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private UserRepository userRepository;

    private Long getCurrentUserId() {
        try {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            if (authentication != null && authentication.isAuthenticated()) {
                Object principal = authentication.getPrincipal();
                if (principal instanceof com.hrm.system.security.CustomUserDetails customUser) {
                    return customUser.getId();
                }
                String username = null;
                if (principal instanceof UserDetails userDetails) {
                    username = userDetails.getUsername();
                } else if (principal instanceof String) {
                    username = (String) principal;
                }

                if (username != null) {
                    Optional<User> user = userRepository.findByEmailIgnoreCase(username.trim());
                    if (user.isEmpty()) {
                        user = userRepository.findByName(username.trim());
                    }

                    if (user.isPresent()) {
                        return user.get().getId();
                    }
                }
            }
        } catch (Exception e) {
            System.err.println("❌ Error getting current user: " + e.getMessage());
        }

        return null;
    }

    @GetMapping
    public ResponseEntity<List<NotificationDto>> getNotifications() {
        Long userId = getCurrentUserId();
        if (userId == null) {
            System.err.println("❌ Unauthorized access to /api/notifications");
            return ResponseEntity.status(401).build();
        }
        return ResponseEntity.ok(notificationService.getNotificationsByUserId(userId));
    }

    @GetMapping("/unread/count")
    public ResponseEntity<Map<String, Long>> getUnreadCount() {
        Long userId = getCurrentUserId();
        if (userId == null) {
            System.err.println("❌ Unauthorized access to /api/notifications/unread/count");
            return ResponseEntity.status(401).build();
        }
        Long count = notificationService.getUnreadCount(userId);
        Map<String, Long> response = new HashMap<>();
        response.put("count", count);
        return ResponseEntity.ok(response);
    }

    @PutMapping("/{id}/read")
    public ResponseEntity<Void> markAsRead(@PathVariable Long id) {
        Long userId = getCurrentUserId();
        if (userId == null) {
            return ResponseEntity.status(401).build();
        }
        notificationService.markAsRead(userId, id);
        return ResponseEntity.ok().build();
    }
    // Unread badge counts for the employee sidebar (My Notices / My Payslips)
    @GetMapping("/unread/badges")
    public ResponseEntity<Map<String, Long>> getEmployeeBadgeCounts() {
        Long userId = getCurrentUserId();
        if (userId == null) {
            return ResponseEntity.status(401).build();
        }
        return ResponseEntity.ok(notificationService.getEmployeeBadgeCounts(userId));
    }

    // Called when the employee opens "My Notices"
    @PutMapping("/read/notices")
    public ResponseEntity<Void> markNoticesAsRead() {
        Long userId = getCurrentUserId();
        if (userId == null) {
            return ResponseEntity.status(401).build();
        }
        notificationService.markNoticesAsRead(userId);
        return ResponseEntity.ok().build();
    }

    // Called when the employee opens "My Payslips"
    @PutMapping("/read/payslips")
    public ResponseEntity<Void> markPayslipsAsRead() {
        Long userId = getCurrentUserId();
        if (userId == null) {
            return ResponseEntity.status(401).build();
        }
        notificationService.markPayslipsAsRead(userId);
        return ResponseEntity.ok().build();
    }

    // Called when the employee opens "My Resignation"
    @PutMapping("/read/resignation")
    public ResponseEntity<Void> markResignationAsRead() {
        Long userId = getCurrentUserId();
        if (userId == null) {
            return ResponseEntity.status(401).build();
        }
        notificationService.markResignationAsRead(userId);
        return ResponseEntity.ok().build();
    }

    @PutMapping("/read/all")
    public ResponseEntity<Void> markAllAsRead() {
        Long userId = getCurrentUserId();
        if (userId == null) {
            return ResponseEntity.status(401).build();
        }
        notificationService.markAllAsRead(userId);
        return ResponseEntity.ok().build();
    }
}