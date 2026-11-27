package com.hrm.system.dto;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class NoticeDto {
    private Long id;

    @NotNull
    private Object userId;

    private String employeeName;

    @NotBlank
    private String noticeType;

    @NotBlank
    @Size(max = 200, message = "Title must be 200 characters or fewer")
    private String title;

    @NotBlank
    @Size(max = 10000, message = "Notice text must be 10000 characters or fewer")
    private String description;

    private LocalDate effectiveDate;
    private String attachmentUrl;
    private LocalDateTime createdAt;
    private Long createdBy;
    private String createdByName;

    /** Optional last day for the employee's reply. */
    private LocalDate replyDeadline;

    // Read-only: filled by the server.
    private LocalDateTime acknowledgedAt;
    private String reply;
    private LocalDateTime repliedAt;
    /** PENDING, ACKNOWLEDGED or REPLIED. */
    private String responseStatus;
    /** True when a reply deadline has passed without a reply. */
    private boolean replyOverdue;

    /** Body of POST /api/notices/{id}/reply. */
    @Data
    @NoArgsConstructor
    public static class ReplyRequest {
        @NotBlank(message = "Write your reply before sending")
        @Size(max = 4000, message = "Your reply must be 4000 characters or fewer")
        private String reply;
    }
}