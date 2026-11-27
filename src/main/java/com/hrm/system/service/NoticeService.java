package com.hrm.system.service;

import com.hrm.system.dto.AuditLogDto;
import com.hrm.system.enumm.AuditAction;
import com.hrm.system.model.Notice;
import com.hrm.system.model.User;
import com.hrm.system.repository.NoticeRepository;
import com.hrm.system.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import jakarta.servlet.http.HttpServletRequest;

import java.util.List;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class NoticeService {

    private final NoticeRepository noticeRepository;
    private final AuditLogService auditLogService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private EmailService emailService;

    @Autowired
    private NotificationService notificationService;

    // ── Convert Entity → DTO ──────────────────────────────────────────────────
    private com.hrm.system.dto.NoticeDto toDto(Notice n) {
        java.util.Set<Long> ids = new java.util.HashSet<>();
        ids.add(n.getUserId());
        if (n.getCreatedBy() != null) ids.add(n.getCreatedBy());
        return toDto(n, userNames(ids));
    }

    /** Loads the names for a list of notices in one query instead of two queries per notice. */
    private List<com.hrm.system.dto.NoticeDto> toDtos(List<Notice> notices) {
        java.util.Set<Long> ids = new java.util.HashSet<>();
        notices.forEach(n -> {
            ids.add(n.getUserId());
            if (n.getCreatedBy() != null) ids.add(n.getCreatedBy());
        });
        java.util.Map<Long, String> names = userNames(ids);
        return notices.stream().map(n -> toDto(n, names)).collect(Collectors.toList());
    }

    private java.util.Map<Long, String> userNames(java.util.Collection<Long> ids) {
        java.util.Map<Long, String> names = new java.util.HashMap<>();
        userRepository.findAllById(ids).forEach(u -> names.put(u.getId(), u.getName()));
        return names;
    }

    private com.hrm.system.dto.NoticeDto toDto(Notice n, java.util.Map<Long, String> names) {
        com.hrm.system.dto.NoticeDto dto = new com.hrm.system.dto.NoticeDto();
        dto.setId(n.getId());
        dto.setUserId(n.getUserId());
        dto.setNoticeType(n.getNoticeType().name());
        dto.setTitle(n.getTitle());
        dto.setDescription(n.getDescription());
        dto.setEffectiveDate(n.getEffectiveDate());
        dto.setAttachmentUrl(n.getAttachmentUrl());
        dto.setCreatedAt(n.getCreatedAt());
        dto.setCreatedBy(n.getCreatedBy());
        dto.setEmployeeName(names.get(n.getUserId()));
        if (n.getCreatedBy() != null) dto.setCreatedByName(names.get(n.getCreatedBy()));

        dto.setReplyDeadline(n.getReplyDeadline());
        dto.setAcknowledgedAt(n.getAcknowledgedAt());
        dto.setReply(n.getReply());
        dto.setRepliedAt(n.getRepliedAt());
        dto.setResponseStatus(n.getRepliedAt() != null ? "REPLIED"
                : n.getAcknowledgedAt() != null ? "ACKNOWLEDGED" : "PENDING");
        dto.setReplyOverdue(n.getReplyDeadline() != null && n.getRepliedAt() == null
                && java.time.LocalDate.now(com.hrm.system.config.AppTimeZone.PKT).isAfter(n.getReplyDeadline()));
        return dto;
    }

    // ── Send Notice ───────────────────────────────────────────────────────────
    @Transactional
    public com.hrm.system.dto.NoticeDto sendNotice(com.hrm.system.dto.NoticeDto dto) {
        // Convert userId to Long if it's a String, Integer, or Long
        Long userIdLong;
        if (dto.getUserId() instanceof String) {
            userIdLong = Long.parseLong((String) dto.getUserId());
        } else if (dto.getUserId() instanceof Long) {
            userIdLong = (Long) dto.getUserId();
        } else if (dto.getUserId() instanceof Integer) {
            userIdLong = ((Integer) dto.getUserId()).longValue();
        } else {
            throw new RuntimeException("Invalid userId type: " + dto.getUserId());
        }

        User employee = userRepository.findById(userIdLong)
                .orElseThrow(() -> new RuntimeException("Employee not found: " + userIdLong));

        Notice notice = new Notice();
        notice.setUserId(userIdLong);
        notice.setNoticeType(Notice.NoticeType.valueOf(dto.getNoticeType().toUpperCase()));
        notice.setTitle(dto.getTitle());
        notice.setDescription(dto.getDescription());
        notice.setEffectiveDate(dto.getEffectiveDate());
        notice.setAttachmentUrl(dto.getAttachmentUrl());
        if (dto.getReplyDeadline() != null
                && dto.getReplyDeadline().isBefore(java.time.LocalDate.now(com.hrm.system.config.AppTimeZone.PKT))) {
            throw new IllegalArgumentException("The reply deadline cannot be in the past");
        }
        notice.setReplyDeadline(dto.getReplyDeadline());

        Notice saved = noticeRepository.save(notice);
        com.hrm.system.dto.NoticeDto savedDto = toDto(saved);

        // Send email notification to employee using simple message
        try {
            String emailSubject = savedDto.getNoticeType() + " Notice: " + savedDto.getTitle();
            String emailBody = String.format(
                    "Dear %s,\n\nYou have received a %s notice:\n\nTitle: %s\nDescription: %s\nEffective Date: %s\n%s\nPlease log in to the HRM system, open My Notices and acknowledge this notice.\n\nRegards,\nHR Department",
                    employee.getName(),
                    savedDto.getNoticeType(),
                    savedDto.getTitle(),
                    savedDto.getDescription(),
                    savedDto.getEffectiveDate() != null ? savedDto.getEffectiveDate().toString() : "N/A",
                    savedDto.getReplyDeadline() != null
                            ? "Please send your written reply through the HRM system by " + savedDto.getReplyDeadline() + ".\n"
                            : ""
            );
            emailService.sendSimpleMessage(employee.getEmail(), emailSubject, emailBody);
        } catch (Exception e) {
            log.warn("Failed to send notice email to {}: {}", employee.getEmail(), e.getMessage());
        }

        // Create in-app notification for employee
        String message = String.format(
                "📢 You have received a %s notice: %s",
                savedDto.getNoticeType(),
                savedDto.getTitle()
        );
        notificationService.createNotification(
                employee.getId(),
                message,
                "NOTICE_RECEIVED",
                savedDto.getCreatedBy(),
                saved.getId()
        );

        // Audit log
        logAudit(AuditAction.CREATE, saved.getId(), "Sent " + savedDto.getNoticeType() + " notice to " + employee.getName());

        return savedDto;
    }

    // ── Get Notices by User ─────────────────────────────────────────────────────
    public List<com.hrm.system.dto.NoticeDto> getNoticesByUserId(Long userId) {
        return toDtos(noticeRepository.findByUserIdOrderByCreatedAtDesc(userId));
    }

    // ── Get All Notices ─────────────────────────────────────────────────────────
    public List<com.hrm.system.dto.NoticeDto> getAllNotices() {
        return toDtos(noticeRepository.findAllByOrderByCreatedAtDesc());
    }

    // ── Employee: acknowledge ─────────────────────────────────────────────────
    /** The employee confirms they have read the notice. Repeating it changes nothing. */
    @Transactional
    public com.hrm.system.dto.NoticeDto acknowledge(Long noticeId, Long currentUserId) {
        Notice notice = ownNotice(noticeId, currentUserId);
        if (notice.getAcknowledgedAt() == null) {
            notice.setAcknowledgedAt(java.time.LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
            noticeRepository.save(notice);
            logAudit(AuditAction.UPDATE, notice.getId(), "Employee acknowledged notice: " + notice.getTitle());
        }
        return toDto(notice);
    }

    // ── Employee: reply ───────────────────────────────────────────────────────
    /** The employee's written reply. It is final: a second reply is refused. */
    @Transactional
    public com.hrm.system.dto.NoticeDto reply(Long noticeId, Long currentUserId, String text) {
        Notice notice = ownNotice(noticeId, currentUserId);
        if (notice.getRepliedAt() != null) {
            throw new IllegalStateException("You have already replied to this notice");
        }
        java.time.LocalDateTime now = java.time.LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        if (notice.getAcknowledgedAt() == null) notice.setAcknowledgedAt(now);
        notice.setReply(text.trim());
        notice.setRepliedAt(now);
        noticeRepository.save(notice);

        String employeeName = userRepository.findById(currentUserId).map(User::getName).orElse("An employee");
        if (notice.getCreatedBy() != null && !notice.getCreatedBy().equals(currentUserId)) {
            notificationService.createNotification(
                    notice.getCreatedBy(),
                    String.format("%s replied to the notice: %s", employeeName, notice.getTitle()),
                    TYPE_REPLY,
                    currentUserId,
                    notice.getId()
            );
        }
        logAudit(AuditAction.UPDATE, notice.getId(), employeeName + " replied to notice: " + notice.getTitle());
        return toDto(notice);
    }

    /** Notification type sent to the sender when an employee replies. */
    public static final String TYPE_REPLY = "NOTICE_REPLY";

    /** Only the employee a notice was sent to may acknowledge or reply to it. */
    private Notice ownNotice(Long noticeId, Long currentUserId) {
        Notice notice = noticeRepository.findById(noticeId)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "Notice not found"));
        if (!notice.getUserId().equals(currentUserId)) {
            throw new org.springframework.security.access.AccessDeniedException("This notice was not sent to you");
        }
        return notice;
    }

    // ── Audit Helper ──────────────────────────────────────────────────────────
    private void logAudit(AuditAction action, Long entityId, String description) {
        try {
            Long userId = getCurrentUserId();
            if (userId == null) {
                log.warn("Audit skipped for [{}] - userId is null", action);
                return;
            }
            auditLogService.log(AuditLogDto.LogRequest.builder()
                    .entityName("Notice")
                    .entityId(entityId)
                    .action(action)
                    .description(description)
                    .performedByUserId(userId)
                    .ipAddress(getClientIp())
                    .build());
            log.info("Audit logged: action={}, entityId={}, userId={}", action, entityId, userId);
        } catch (Exception e) {
            log.warn("Audit log failed for [{}]: {}", action, e.getMessage());
        }
    }

    private Long getCurrentUserId() {
        try {
            ServletRequestAttributes attr =
                    (ServletRequestAttributes) RequestContextHolder.currentRequestAttributes();
            Object userId = attr.getRequest().getAttribute("userId");
            if (userId != null) {
                return Long.parseLong(userId.toString());
            }
            log.warn("userId attribute not found in request");
            return null;
        } catch (Exception e) {
            log.warn("Could not get current userId: {}", e.getMessage());
            return null;
        }
    }

    private String getClientIp() {
        try {
            HttpServletRequest request =
                    ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes())
                            .getRequest();
            String ip = request.getHeader("X-Forwarded-For");
            return ip != null ? ip.split(",")[0] : request.getRemoteAddr();
        } catch (Exception e) {
            return "unknown";
        }
    }
}
