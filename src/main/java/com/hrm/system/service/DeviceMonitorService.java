package com.hrm.system.service;

import com.hrm.system.config.AppTimeZone;
import com.hrm.system.dto.OfficeHoursDto;
import com.hrm.system.model.DeviceStatus;
import com.hrm.system.model.Role;
import com.hrm.system.model.User;
import com.hrm.system.repository.DeviceStatusRepository;
import com.hrm.system.repository.EmployeeProfileRepository;
import com.hrm.system.repository.UserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Watches the fingerprint device. If nothing reaches the server during the check-in window of a
 * working day, HR is told (in HRM and by email) the same day, instead of finding out later that
 * attendance is missing or wrong. When the device reaches the server again, HR is told it's back.
 */
@Slf4j
@Service
public class DeviceMonitorService {

    /** How long after shift start + grace to wait before calling the device silent. */
    static final Duration QUIET_ALLOWANCE = Duration.ofMinutes(20);
    /** The check-in window ends this long after shift start; later silence is normal. */
    static final Duration WINDOW_LENGTH = Duration.ofHours(3);
    /** Contact this long before shift start already counts for the day (early arrivals). */
    static final Duration EARLY_CONTACT = Duration.ofHours(3);

    public static final String TYPE_OFFLINE = "DEVICE_OFFLINE";
    public static final String TYPE_ONLINE = "DEVICE_ONLINE";

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("d MMM, h:mm a");

    private final DeviceStatusRepository statusRepository;
    private final OfficeHoursService officeHoursService;
    private final HolidayService holidayService;
    private final EmployeeProfileRepository employeeProfileRepository;
    private final UserRepository userRepository;
    private final NotificationService notificationService;
    private final EmailService emailService;

    public DeviceMonitorService(DeviceStatusRepository statusRepository,
                                OfficeHoursService officeHoursService,
                                HolidayService holidayService,
                                EmployeeProfileRepository employeeProfileRepository,
                                UserRepository userRepository,
                                NotificationService notificationService,
                                EmailService emailService) {
        this.statusRepository = statusRepository;
        this.officeHoursService = officeHoursService;
        this.holidayService = holidayService;
        this.employeeProfileRepository = employeeProfileRepository;
        this.userRepository = userRepository;
        this.notificationService = notificationService;
        this.emailService = emailService;
    }

    // ── Called by the webhook ────────────────────────────────────────────────

    /** Minutes the device clock is ahead (+) or behind (-) HRM, from the latest scan. Kept in memory. */
    private volatile Long clockOffsetMinutes;

    public void recordClockOffset(Long minutes) {
        if (minutes == null) return;
        Long previous = clockOffsetMinutes;
        clockOffsetMinutes = minutes;
        if (Math.abs(minutes) > com.hrm.system.util.BiometricEventTime.MAX_DIFFERENCE.toMinutes()
                && (previous == null || Math.abs(previous - minutes) > 5)) {
            log.warn("Fingerprint device clock is {} minutes {} HRM. HRM uses its own time for scans; set the device clock.",
                    Math.abs(minutes), minutes < 0 ? "behind" : "ahead of");
        }
    }

    /** Every accepted call from the device. Closes an open alert. */
    @Transactional
    public void recordContact(boolean carriesScan) {
        LocalDateTime now = nowPkt();
        DeviceStatus status = load();
        status.setLastContactAt(now);
        if (carriesScan) status.setLastScanAt(now);
        boolean wasOffline = status.isAlertOpen();
        if (wasOffline) {
            status.setAlertOpen(false);
        }
        statusRepository.save(status);
        if (wasOffline) {
            String silent = status.getAlertSince() != null
                    ? "it was silent since " + status.getAlertSince().format(DATE_TIME)
                    : "it had not been heard from before";
            notifyHr(TYPE_ONLINE,
                    "✅ Fingerprint device is back online (" + silent + ").",
                    "Fingerprint device is back online",
                    "The fingerprint device is sending scans again (" + silent + ").\n\n"
                            + "Scans the device stored while it was offline are recorded with their real scan time, "
                            + "but please check today's attendance for anyone missing.");
        }
    }

    // ── Scheduled check ──────────────────────────────────────────────────────

    /** Every 10 minutes, and once right after startup (a redeploy shouldn't delay the alert). */
    @Scheduled(cron = "0 */10 * * * *", zone = "Asia/Karachi")
    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    @Transactional
    public void checkDevice() {
        try {
            check(nowPkt());
        } catch (Exception e) {
            log.warn("Device check failed: {}", e.getMessage());
        }
    }

    /** Raises the offline alert when appropriate. Package-visible for tests. */
    void check(LocalDateTime now) {
        Window window = windowFor(now.toLocalDate());
        if (window == null || now.isBefore(window.alertFrom) || now.isAfter(window.until)) return;
        if (employeeProfileRepository.countByBiometricPersonIdIsNotNull() == 0) return;

        DeviceStatus status = load();
        if (status.isAlertOpen() || window.date.equals(status.getLastAlertDate())) return;
        LocalDateTime last = status.getLastContactAt();
        if (last != null && !last.isBefore(window.contactFrom)) return; // heard from it today

        status.setAlertOpen(true);
        status.setAlertSince(last);
        status.setLastAlertDate(window.date);
        statusRepository.save(status);

        String lastSeen = last == null ? "never" : last.format(DATE_TIME);
        log.warn("Fingerprint device silent: nothing received since {}", lastSeen);
        notifyHr(TYPE_OFFLINE,
                "⚠️ Fingerprint device hasn't sent anything today (last contact: " + lastSeen + "). Check the device and internet.",
                "Fingerprint device is not sending attendance",
                "No fingerprint scans have reached HRM since the shift started at " + window.shiftStart.format(TIME)
                        + " today. Last contact from the device: " + lastSeen + ".\n\n"
                        + "Please check:\n"
                        + "  1. The device has power and is connected to the internet.\n"
                        + "  2. The office internet is working.\n"
                        + "  3. The device's HTTP host / webhook settings were not changed (URL and key).\n\n"
                        + "Until it is fixed, check-ins are not being recorded. You will get another message as soon as it is back.");
    }

    // ── Status for the Attendance page ───────────────────────────────────────

    @Transactional(readOnly = true)
    public Map<String, Object> status() {
        LocalDateTime now = nowPkt();
        DeviceStatus status = statusRepository.findById(DeviceStatus.SINGLETON_ID).orElseGet(DeviceStatus::new);
        Window window = windowFor(now.toLocalDate());

        String state;
        if (status.isAlertOpen()) state = "OFFLINE";
        else if (status.getLastContactAt() == null) state = "NEVER";
        else if (window != null && !now.isBefore(window.contactFrom) && status.getLastContactAt().isBefore(window.contactFrom)) state = "WAITING";
        else state = "ONLINE";

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("state", state);
        body.put("lastContactAt", iso(status.getLastContactAt()));
        body.put("lastScanAt", iso(status.getLastScanAt()));
        body.put("alertSince", status.isAlertOpen() ? iso(status.getAlertSince()) : null);
        body.put("workingDay", window != null);
        body.put("shiftStart", window != null ? window.shiftStart.toString() : null);
        body.put("serverTime", iso(now));
        body.put("clockOffsetMinutes", clockOffsetMinutes);
        return body;
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    /** The check-in window for a date, or null when no one is expected (weekend or holiday). */
    Window windowFor(LocalDate date) {
        DayOfWeek dow = date.getDayOfWeek();
        if (dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY) return null;
        if (holidayService.isHoliday(date)) return null;
        OfficeHoursDto hours = officeHoursService.get();
        LocalTime start = LocalTime.parse(hours.getWorkdayStart());
        LocalDateTime shiftStart = date.atTime(start);
        return new Window(
                date,
                start,
                shiftStart.minus(EARLY_CONTACT),
                shiftStart.plusMinutes(hours.getGraceMinutes()).plus(QUIET_ALLOWANCE),
                shiftStart.plus(WINDOW_LENGTH));
    }

    record Window(LocalDate date, LocalTime shiftStart, LocalDateTime contactFrom,
                  LocalDateTime alertFrom, LocalDateTime until) {}

    private DeviceStatus load() {
        return statusRepository.findById(DeviceStatus.SINGLETON_ID).orElseGet(DeviceStatus::new);
    }

    private void notifyHr(String type, String message, String emailSubject, String emailBody) {
        List<User> hr = new ArrayList<>(userRepository.findByRole(Role.SUPERADMIN));
        hr.addAll(userRepository.findByRole(Role.ADMIN));
        for (User user : hr) {
            if (!user.isEnabled()) continue;
            notificationService.createNotification(user.getId(), message, type, null, null);
            try {
                emailService.sendSimpleMessage(user.getEmail(), emailSubject,
                        "Dear " + user.getName() + ",\n\n" + emailBody + "\n\nHRM System");
            } catch (Exception e) {
                log.warn("Device alert email to user {} failed: {}", user.getId(), e.getMessage());
            }
        }
    }

    private static LocalDateTime nowPkt() {
        return LocalDateTime.now(AppTimeZone.PKT).withNano(0);
    }

    private static String iso(LocalDateTime t) {
        return t == null ? null : t.atZone(AppTimeZone.PKT).toOffsetDateTime().toString();
    }
}
