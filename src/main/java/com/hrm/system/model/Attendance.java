package com.hrm.system.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Entity
@EntityListeners(AttendanceBonusListener.class)
public class Attendance {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private LocalDate date;
    private String status; // e.g. PRESENT, ABSENT
    private LocalDateTime checkIn;
    private LocalDateTime checkOut;

    /**
     * True when the check-out was filled in by the night job because the employee never checked
     * out ("forgot to check out"). Any real check-out (scan, web, HR edit) clears it.
     */
    @Setter(AccessLevel.NONE)
    private Boolean autoCheckedOut;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id")
    @JsonIgnore  // prevents Attendance → User → Attendance loop
    private User user;

    /** A real check-out. */
    public void setCheckOut(LocalDateTime checkOut) {
        this.checkOut = checkOut;
        this.autoCheckedOut = false;
    }

    /** The night job closing a punch the employee left open. */
    public void autoCheckOut(LocalDateTime at) {
        this.checkOut = at;
        this.autoCheckedOut = true;
    }
}