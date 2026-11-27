package com.hrm.system.controller;

import com.hrm.system.service.DeviceMonitorService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Whether the fingerprint device is reaching the server, for the Attendance pages. */
@RestController
public class DeviceStatusController {

    private final DeviceMonitorService deviceMonitor;

    public DeviceStatusController(DeviceMonitorService deviceMonitor) {
        this.deviceMonitor = deviceMonitor;
    }

    @GetMapping("/api/attendance/device-status")
    @PreAuthorize("hasRole('SUPERADMIN') or hasRole('ADMIN')")
    public ResponseEntity<Map<String, Object>> status() {
        return ResponseEntity.ok(deviceMonitor.status());
    }
}
