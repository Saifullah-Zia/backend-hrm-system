package com.hrm.system.model;

import jakarta.persistence.*;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;
import java.util.List;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Entity
@EntityListeners(AuditingEntityListener.class)
public class Department {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @NotBlank
    @Column(unique = true , nullable = false)
    private  String name;

    private String description;

    @OneToMany(mappedBy = "department",cascade = CascadeType.ALL)
    private List<EmployeeProfile> employee;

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
