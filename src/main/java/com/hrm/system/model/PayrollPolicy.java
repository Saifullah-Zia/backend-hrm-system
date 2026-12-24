package com.hrm.system.model;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "payroll_policies")
@EntityListeners(AuditingEntityListener.class)
public class PayrollPolicy {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "late_deduction_rule", columnDefinition = "TEXT")
    private String lateDeductionRule;

    @Column(name = "unpaid_leave_deduction_rule", columnDefinition = "TEXT")
    private String unpaidLeaveDeductionRule;

    @Column(name = "absent_deduction_rule", columnDefinition = "TEXT")
    private String absentDeductionRule;

    @Column(name = "income_tax_rule", columnDefinition = "TEXT")
    private String incomeTaxRule;

    // Paid when the month has no absence, no leave and no check-in later than the limit below
    @Column(name = "punctuality_bonus_amount")
    private Double punctualityBonusAmount;

    // Minutes after shift start: a check-in later than this cancels the punctuality bonus
    @Column(name = "bonus_late_limit_minutes")
    private Integer bonusLateLimitMinutes;

    // Lates after the grace period allowed in a month before the bonus is lost (null = 1)
    @Column(name = "bonus_allowed_lates")
    private Integer bonusAllowedLates;

    @Column(name = "is_active", nullable = false)
    private Boolean isActive = true;

    @Column(name = "description")
    private String description;

    @CreatedDate
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @LastModifiedDate
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
