package com.hrm.system.model;

import jakarta.persistence.*;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.*;
import org.springframework.data.annotation.CreatedBy;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Entity
@EntityListeners(AuditingEntityListener.class)
public class Notice {

    @jakarta.persistence.Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @NotNull
    private Long userId;

    @NotNull
    @Enumerated(EnumType.STRING)
    private NoticeType noticeType;

    @NotBlank
    private String title;

    @NotBlank
    @Column(columnDefinition = "TEXT")
    private String description;

    private LocalDate effectiveDate;

    private String attachmentUrl;

    /** Optional: the last day the employee may reply (show cause notices). */
    private LocalDate replyDeadline;

    /** When the employee confirmed they had read the notice. */
    private LocalDateTime acknowledgedAt;

    /** The employee's written reply. Once sent it cannot be changed. */
    @Column(columnDefinition = "TEXT")
    private String reply;

    private LocalDateTime repliedAt;

    @CreatedDate
    @Column(updatable = false)
    private LocalDateTime createdAt;

    @CreatedBy
    private Long createdBy;

    public enum NoticeType {
        TERMINATION,
        WARNING
    }
}