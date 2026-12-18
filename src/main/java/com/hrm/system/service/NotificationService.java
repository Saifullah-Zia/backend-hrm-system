package com.hrm.system.service;

import com.hrm.system.dto.NotificationDto;
import com.hrm.system.model.PayrollStatus;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import com.hrm.system.model.Notification;
import com.hrm.system.repository.NotificationRepository;
import com.hrm.system.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.stream.Collectors;

@Service
public class NotificationService {

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private UserRepository userRepository;

    public void createNotification(
            Long userId,
            String message,
            String type,
            Long createdBy,
            Long referenceId
    ) {

        try {
            Notification notification = new Notification();

            notification.setUserId(userId);
            notification.setMessage(message);
            notification.setType(type);
            notification.setCreatedBy(createdBy != null ? createdBy : (userId != null ? userId : 1L));
            notification.setReferenceId(referenceId);

            notificationRepository.save(notification);
        } catch (Exception e) {
            System.err.println("Warning: Failed to save notification for user " + userId + ": " + e.getMessage());
        }
    }

    public List<NotificationDto> getNotificationsByUserId(Long userId) {

        return notificationRepository
                .findByUserIdOrderByCreatedAtDesc(userId)
                .stream()
                .map(this::convertToDto)
                .collect(Collectors.toList());
    }

    public Long getUnreadCount(Long userId) {

        Long count = notificationRepository
                .countByUserIdAndStatus(userId, "UNREAD");

        return count != null ? count : 0L;
    }

    @Transactional
    public void markAsRead(Long userId, Long notificationId) {
        notificationRepository.markAsRead(userId, notificationId);
    }

    @Transactional
    public void markAllAsRead(Long userId) {
        notificationRepository.markAllAsRead(userId);
    }
    // ── Employee sidebar badges ──────────────────────────────────────────────

    public static final String TYPE_NOTICE = "NOTICE_RECEIVED";
    public static final String TYPE_PAYROLL = "PAYROLL";
    public static final String TYPE_RESIGNATION = "RESIGNATION";

    /** Statuses an employee is allowed to see on the My Payslips page. */
    private static final Set<PayrollStatus> EMPLOYEE_VISIBLE_PAYROLL_STATUSES =
            Set.of(PayrollStatus.APPROVED, PayrollStatus.PAID);

    public Map<String, Long> getEmployeeBadgeCounts(Long userId) {
        Long notices = notificationRepository.countDistinctUnreadReferencesByType(userId, TYPE_NOTICE);
        Long payslips = notificationRepository.countUnreadPayslips(userId, EMPLOYEE_VISIBLE_PAYROLL_STATUSES);

        Map<String, Long> counts = new HashMap<>();
        counts.put("notices", notices != null ? notices : 0L);
        counts.put("payslips", payslips != null ? payslips : 0L);
        Long resignation = notificationRepository.countDistinctUnreadReferencesByType(userId, TYPE_RESIGNATION);
        counts.put("resignation", resignation != null ? resignation : 0L);
        return counts;
    }

    @Transactional
    public void markNoticesAsRead(Long userId) {
        notificationRepository.markAllAsReadByType(userId, TYPE_NOTICE);
    }

    @Transactional
    public void markResignationAsRead(Long userId) {
        notificationRepository.markAllAsReadByType(userId, TYPE_RESIGNATION);
    }

    @Transactional
    public void markPayslipsAsRead(Long userId) {
        notificationRepository.markAllAsReadByType(userId, TYPE_PAYROLL);
    }

    private NotificationDto convertToDto(Notification notification) {

        NotificationDto dto = new NotificationDto();

        dto.setId(notification.getId());
        dto.setMessage(notification.getMessage());
        dto.setType(notification.getType());
        dto.setStatus(notification.getStatus());
        dto.setUserId(notification.getUserId());
        dto.setCreatedBy(notification.getCreatedBy());
        dto.setReferenceId(notification.getReferenceId());
        dto.setCreatedAt(notification.getCreatedAt());

        LocalDateTime createdAt = notification.getCreatedAt();

        if (createdAt != null) {

            LocalDateTime now = LocalDateTime.now();

            long minutes = ChronoUnit.MINUTES.between(createdAt, now);
            long hours = ChronoUnit.HOURS.between(createdAt, now);
            long days = ChronoUnit.DAYS.between(createdAt, now);

            if (minutes < 1) {
                dto.setTimeAgo("Just now");
            } else if (minutes < 60) {
                dto.setTimeAgo(minutes + "m ago");
            } else if (hours < 24) {
                dto.setTimeAgo(hours + "h ago");
            } else {
                dto.setTimeAgo(days + "d ago");
            }
        }

        if (notification.getCreatedBy() != null) {

            userRepository.findById(notification.getCreatedBy())
                    .ifPresent(user ->
                            dto.setCreatedByName(user.getName()));
        }

        return dto;
    }
}