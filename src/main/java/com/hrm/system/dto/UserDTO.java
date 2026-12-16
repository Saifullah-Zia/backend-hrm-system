package com.hrm.system.dto;

import com.hrm.system.model.ProbationStatus;
import com.hrm.system.model.Role;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class UserDTO {

    private Long id;
    private String name;
    private String email;
    private Role role;

    // probation
    private LocalDate probationStartDate;
    private LocalDate probationEndDate;
    private ProbationStatus probationStatus;

    // attendance access
    private boolean webCheckInAllowed;
    private boolean outsideAccessAllowed;

    // account state
    /** ACTIVE, DEACTIVATED, or UNVERIFIED (signed up but never confirmed the email). */
    private String accountStatus;
    private java.time.LocalDateTime deactivatedAt;
    private boolean mustChangePassword;
    private java.time.LocalDateTime lastSeenAt;
    /** Minutes since the person was last active in the app (null if never); avoids time-zone guessing in the browser. */
    private Long lastSeenMinutesAgo;
    private java.time.LocalDateTime createdAt;

    // from the employee profile, when there is one
    private String employeeCode;
    private String departmentName;
    private String positionTitle;
}