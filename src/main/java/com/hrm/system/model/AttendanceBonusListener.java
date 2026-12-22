package com.hrm.system.model;

import com.hrm.system.service.PunctualityBonusAlertService;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PostUpdate;

/**
 * Every saved attendance record (device scan, web check-in, HR edit, absence job, leave
 * approval) is handed to the punctuality bonus check, which runs after the change is committed.
 */
public class AttendanceBonusListener {

    @PostPersist
    @PostUpdate
    public void saved(Attendance attendance) {
        if (attendance.getUser() == null || attendance.getDate() == null) return;
        PunctualityBonusAlertService.queue(attendance.getUser().getId(), attendance.getDate());
    }
}
