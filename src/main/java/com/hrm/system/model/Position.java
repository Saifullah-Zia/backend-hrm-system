package com.hrm.system.model;

import jakarta.persistence.*;
import jakarta.persistence.Id;
import jakarta.validation.constraints.NotBlank;
import lombok.*;
import org.springframework.data.annotation.*;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;
import java.time.LocalDateTime;
import java.util.List;

@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Entity
@Table(name = "positions")
@EntityListeners(AuditingEntityListener.class)
public class Position {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @NotBlank
    @Column(unique = true, nullable = false)
    private String title;

    private String description;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "department_id")
    private Department department;

    @OneToMany(mappedBy = "position", fetch = FetchType.LAZY)
    private List<EmployeeProfile> employees;

    @CreatedDate
    @Column(updatable = false)
    private LocalDateTime createdAt;

    @LastModifiedDate
    private LocalDateTime updatedAt;

    private String createdBy;

    private String updatedBy;

    // These columns are text, but the app-wide auditor is a numeric user id, so they are
    // filled here instead of by @CreatedBy/@LastModifiedBy (which failed with a type error).
    @PrePersist
    void stampCreatedBy() {
        String who = com.hrm.system.config.AuditorAwareImpl.currentUserIdText();
        this.createdBy = who;
        this.updatedBy = who;
    }

    @PreUpdate
    void stampUpdatedBy() {
        this.updatedBy = com.hrm.system.config.AuditorAwareImpl.currentUserIdText();
    }
}
