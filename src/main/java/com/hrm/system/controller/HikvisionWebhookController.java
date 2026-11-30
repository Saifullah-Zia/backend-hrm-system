package com.hrm.system.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hrm.system.model.EmployeeProfile;
import com.hrm.system.repository.AttendanceRepository;
import com.hrm.system.repository.EmployeeProfileRepository;
import com.hrm.system.service.AttendanceService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

@RestController
@RequestMapping("/api/hikvision")
public class HikvisionWebhookController {

    private final EmployeeProfileRepository employeeProfileRepository;
    private final AttendanceRepository attendanceRepository;
    private final AttendanceService attendanceService;
    private final com.hrm.system.service.DeviceMonitorService deviceMonitor;
    private final ObjectMapper objectMapper;

    @org.springframework.beans.factory.annotation.Value("${hikvision.webhook.secret:}")
    private String webhookSecret;

    @org.springframework.beans.factory.annotation.Value("${office.allowed.ips:58.65.129.12}")
    private String allowedOfficeIps;


    public HikvisionWebhookController(EmployeeProfileRepository employeeProfileRepository,
                                      AttendanceRepository attendanceRepository,
                                      AttendanceService attendanceService,
                                      com.hrm.system.service.DeviceMonitorService deviceMonitor) {
        this.deviceMonitor = deviceMonitor;
        this.employeeProfileRepository = employeeProfileRepository;
        this.attendanceRepository = attendanceRepository;
        this.attendanceService = attendanceService;
        this.objectMapper = new ObjectMapper();
    }

    @PostMapping("/webhook")
    public ResponseEntity<?> handleWebhook(@RequestParam Map<String, String> formData,
                                           @RequestParam(required = false) MultipartFile file,
                                           jakarta.servlet.http.HttpServletRequest request) {
        if (!isTrustedDevice(request, formData.get("key"))) {
            System.out.println("Rejected Hikvision webhook call from " + com.hrm.system.util.IpUtil.getClientIp(request));
            return ResponseEntity.status(403).body("Forbidden");
        }
        // The device reached us: keeps the "device offline" alert accurate. Never blocks the event.
        try {
            String raw = formData.get("event_log");
            deviceMonitor.recordContact(raw != null && raw.contains("employeeNoString"));
        } catch (Exception e) {
            System.out.println("Device status update failed: " + e.getMessage());
        }
        try {
            // Hikvision sends event data as JSON string in event_log field
            String eventLogJson = formData.get("event_log");
            if (eventLogJson == null || eventLogJson.isBlank()) {
                // Nothing to process - acknowledge so the device doesn't retry.
                return ResponseEntity.ok("Ignored: no event_log field present");
            }

            // Parse the JSON structure
            JsonNode rootNode = objectMapper.readTree(eventLogJson);
            JsonNode accessControllerEvent = rootNode.path("AccessControllerEvent");

            // Ignore events that are not successful verifications (e.g. failed/invalid scans,
            // door events, tamper alarms, etc). Returning 200 here (instead of an error) tells
            // the device the event was handled, so it stops endlessly retrying events we don't
            // care about. This is what was causing the same old failed event to be resent
            // forever - the controller was returning 404/400 for it, so the device kept retrying.
            String currentVerifyMode = accessControllerEvent.has("currentVerifyMode")
                    ? accessControllerEvent.get("currentVerifyMode").asText()
                    : null;
            if ("invalid".equalsIgnoreCase(currentVerifyMode)) {
                System.out.println("Ignoring invalid/failed verification event");
                return ResponseEntity.ok("Ignored: invalid verification event");
            }

            // Extract employee ID. On a SUCCESSFUL verification, Hikvision access controllers
            // send the real employee number in "employeeNoString". "verifyNo" is not the
            // employee ID - it's an internal counter and should only be used as a last resort
            // fallback, if at all.
            Integer employeeId = null;
            if (accessControllerEvent.has("employeeNoString")
                    && !accessControllerEvent.get("employeeNoString").asText().isBlank()) {
                try {
                    employeeId = Integer.parseInt(accessControllerEvent.get("employeeNoString").asText().trim());
                } catch (NumberFormatException ignored) {
                    // Not numeric - leave employeeId null and fall through below.
                }
            }
            if (employeeId == null && accessControllerEvent.has("verifyNo")) {
                employeeId = accessControllerEvent.get("verifyNo").asInt();
            }

            if (employeeId == null || employeeId <= 0) {
                // Acknowledge with 200 so the device does not keep retrying an event we can
                // never resolve into an employee.
                System.out.println("No usable employee ID field found in event, ignoring event");
                return ResponseEntity.ok("Ignored: no employee ID in event data");
            }

            // Create final variable for lambda
            final Integer finalEmployeeId = employeeId;

            // Look up employee by biometricPersonId
            EmployeeProfile profile = employeeProfileRepository.findByBiometricPersonId(finalEmployeeId)
                    .orElse(null);

            if (profile == null) {
                // Acknowledge with 200 (not 404) so the device doesn't keep retrying this
                // event forever just because we haven't mapped this person yet.
                System.out.println("No employee found with biometric Person ID: " + finalEmployeeId);
                return ResponseEntity.ok(
                        "Ignored: no employee found with biometric Person ID " + finalEmployeeId);
            }

            Long userId = profile.getUser().getId();

            // Parse event timestamp to determine date
            String dateTime = rootNode.has("dateTime") ? rootNode.get("dateTime").asText() : null;
            // The scan time from the device, not the moment the event reached us.
            java.time.ZonedDateTime receivedAt = java.time.ZonedDateTime.now(com.hrm.system.config.AppTimeZone.PKT);
            java.time.ZonedDateTime scanTime = com.hrm.system.util.BiometricEventTime.resolve(dateTime, receivedAt);
            deviceMonitor.recordClockOffset(com.hrm.system.util.BiometricEventTime.offsetMinutes(dateTime, receivedAt));
            System.out.println("Processing attendance for employee ID: " + employeeId + ", user ID: " + userId + ", scan time: " + scanTime + ", received: " + receivedAt + ", device timestamp: " + dateTime);

            // The scan is filed under the shift it belongs to (an after-midnight scan belongs
            // to the shift that started the evening before). First scan = check-in, later = check-out.
            String outcome = attendanceService.recordBiometricScan(userId, scanTime);
            return ResponseEntity.ok(outcome + " for employee ID: " + employeeId);

        } catch (Exception e) {
            // Still return 200 for unexpected errors related to event content, to avoid
            // infinite device retries. Log the error so it's visible in Railway logs.
            System.out.println("Error processing webhook: " + e.getMessage());
            e.printStackTrace();
            return ResponseEntity.ok("Acknowledged (error logged)");
        }
    }

    /** With HIKVISION_WEBHOOK_SECRET set, the device URL must carry ?key=<secret>. Otherwise only the office IP is accepted. */
    private boolean isTrustedDevice(jakarta.servlet.http.HttpServletRequest request, String key) {
        if (webhookSecret != null && !webhookSecret.isBlank()) {
            return key != null && java.security.MessageDigest.isEqual(
                    webhookSecret.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    key.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        return com.hrm.system.util.IpUtil.isAllowedIp(com.hrm.system.util.IpUtil.getClientIp(request), allowedOfficeIps, false);
    }

}