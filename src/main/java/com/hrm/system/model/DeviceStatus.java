package com.hrm.system.model;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * One row (id 1) describing the fingerprint device: when it last reached the server and whether an
 * "offline" alert is open. Kept in the database so a server restart doesn't forget it.
 * All times are Pakistan time.
 */
@Getter
@Setter
@Entity
@Table(name = "device_status")
public class DeviceStatus {

    public static final long SINGLETON_ID = 1L;

    @Id
    private Long id = SINGLETON_ID;

    /** Last accepted webhook call of any kind (scan, door event, etc). */
    private LocalDateTime lastContactAt;

    /** Last call that carried an employee's fingerprint/face scan. */
    private LocalDateTime lastScanAt;

    /** True while HR has been told the device is offline and it hasn't come back yet. */
    private boolean alertOpen;

    private LocalDateTime alertSince;

    /** The shift date the last alert was raised for: at most one alert per day. */
    private LocalDate lastAlertDate;
}
