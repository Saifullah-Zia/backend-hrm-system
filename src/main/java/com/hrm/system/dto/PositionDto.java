package com.hrm.system.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.*;

import java.time.LocalDateTime;

@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
public class PositionDto {
    private Long id;

    @NotBlank(message = "Position title is required")
    @Size(max = 100, message = "Position title must be 100 characters or fewer")
    private String title;

    @Size(max = 255, message = "Description must be 255 characters or fewer")
    private String description;

    private Long departmentId;

    /** Read-only: filled in by the server. */
    private String departmentName;

    /** Read-only: how many employee profiles hold this position. */
    private long employeeCount;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private String createdBy;
    private String updatedBy;
}
