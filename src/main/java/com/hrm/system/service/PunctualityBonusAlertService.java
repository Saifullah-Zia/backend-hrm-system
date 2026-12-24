package com.hrm.system.service;

import com.hrm.system.config.AppTimeZone;
import com.hrm.system.model.Attendance;
import com.hrm.system.model.User;
import com.hrm.system.repository.AttendanceRepository;
import com.hrm.system.repository.UserRepository;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.util.HtmlUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Tells an employee straight away, by email and in-app notification, when something in their
 * attendance means they will not get this month's punctuality bonus: a check-in later than the
 * policy limit after shift start, more lates after the grace period than the policy allows, an absent
 * day, or a leave day. Sent once per employee per month.
 */
@Service
public class PunctualityBonusAlertService {

    private static final Logger log = LoggerFactory.getLogger(PunctualityBonusAlertService.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);
    private static final Object TX_KEY = new Object();

    /** Set once Spring has built the service; the JPA listener is not a Spring bean. */
    private static volatile PunctualityBonusAlertService instance;

    private final AttendanceRepository attendanceRepository;
    private final UserRepository userRepository;
    private final OfficeHoursService officeHoursService;
    private final PayrollCalculationService payrollCalculationService;
    private final EmailService emailService;
    private final NotificationService notificationService;
    private final JdbcTemplate jdbc;

    public PunctualityBonusAlertService(AttendanceRepository attendanceRepository, UserRepository userRepository,
                                        OfficeHoursService officeHoursService,
                                        PayrollCalculationService payrollCalculationService,
                                        EmailService emailService, NotificationService notificationService,
                                        JdbcTemplate jdbc) {
        this.attendanceRepository = attendanceRepository;
        this.userRepository = userRepository;
        this.officeHoursService = officeHoursService;
        this.payrollCalculationService = payrollCalculationService;
        this.emailService = emailService;
        this.notificationService = notificationService;
        this.jdbc = jdbc;
    }

    @PostConstruct
    void register() {
        instance = this;
    }

    private record Key(Long userId, LocalDate date) {}

    /** Called for every saved attendance record. The check runs in the background after commit. */
    @SuppressWarnings("unchecked")
    public static void queue(Long userId, LocalDate date) {
        PunctualityBonusAlertService service = instance;
        if (service == null || userId == null || date == null) return;
        Key key = new Key(userId, date);
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            CompletableFuture.runAsync(() -> service.checkAll(Set.of(key)));
            return;
        }
        Set<Key> pending = (Set<Key>) TransactionSynchronizationManager.getResource(TX_KEY);
        if (pending == null) {
            Set<Key> batch = new LinkedHashSet<>();
            TransactionSynchronizationManager.bindResource(TX_KEY, batch);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() {
                    Set<Key> copy = new LinkedHashSet<>(batch);
                    CompletableFuture.runAsync(() -> service.checkAll(copy));
                }
                @Override public void afterCompletion(int status) {
                    TransactionSynchronizationManager.unbindResourceIfPossible(TX_KEY);
                }
            });
            pending = batch;
        }
        pending.add(key);
    }

    private void checkAll(Set<Key> keys) {
        BigDecimal amount;
        try {
            amount = payrollCalculationService.punctualityBonusAmount();
        } catch (Exception e) {
            log.warn("Punctuality bonus check skipped: {}", e.getMessage());
            return;
        }
        if (amount.signum() == 0) return; // bonus switched off
        for (Key key : keys) {
            try {
                check(key.userId(), key.date(), amount);
            } catch (Exception e) {
                log.warn("Punctuality bonus check for user {} on {} failed: {}", key.userId(), key.date(), e.getMessage());
            }
        }
    }

    private void check(Long userId, LocalDate date, BigDecimal amount) {
        LocalDate today = LocalDate.now(AppTimeZone.PKT);
        // Only news about the running month (or a later one, e.g. approved leave next month), plus
        // the last few days so a month-end absence marked on the 1st still counts. Corrections to
        // months already finished never send anything.
        if (YearMonth.from(date).isBefore(YearMonth.from(today)) && date.isBefore(today.minusDays(3))) return;

        Optional<Attendance> record = attendanceRepository.findByUserIdAndDate(userId, date);
        if (record.isEmpty()) return;
        String reason = reason(record.get());
        if (reason == null) return;

        User user = userRepository.findById(userId).orElse(null);
        if (user == null || !user.isEnabled() || user.isDeactivated()
                || user.getEmail() == null || user.getEmail().isBlank()) return;

        YearMonth month = YearMonth.from(date);
        int inserted = jdbc.update("""
                INSERT INTO punctuality_bonus_alert (user_id, month, reason, shift_date, sent_at)
                VALUES (?, ?, ?, ?, ?) ON CONFLICT (user_id, month) DO NOTHING""",
                userId, month.toString(), reason, date, LocalDateTime.now(AppTimeZone.PKT));
        if (inserted == 0) return; // already told this month

        String monthName = month.format(MONTH);
        try {
            notificationService.createNotification(userId,
                    "You will not get the " + monthName + " punctuality bonus. " + reason,
                    NotificationService.TYPE_PAYROLL, null, null);
        } catch (Exception e) {
            log.warn("Punctuality bonus notification for user {} failed: {}", userId, e.getMessage());
        }
        try {
            emailService.sendHtmlMessage(user.getEmail().trim(),
                    "Your punctuality bonus for " + monthName, html(user, monthName, reason, amount, month));
            log.info("Punctuality bonus email sent to user {} for {}", userId, month);
        } catch (Exception e) {
            // Let a later attendance change try again
            jdbc.update("DELETE FROM punctuality_bonus_alert WHERE user_id = ? AND month = ?", userId, month.toString());
            log.warn("Punctuality bonus email to user {} failed: {}", userId, e.getMessage());
        }
    }

    /** Why this day ends the bonus, in plain words; null if it doesn't. */
    String reason(Attendance a) {
        String day = a.getDate().format(DAY);
        String status = a.getStatus() == null ? "" : a.getStatus();
        switch (status) {
            case "ABSENT":
                return "You were marked absent on " + day + ".";
            case "ON_LEAVE":
                return "You have approved leave on " + day + ".";
            case "UNPAID_LEAVE":
                return "You have unpaid leave on " + day + ".";
            case "LATE": {
                if (a.getCheckIn() == null) return null;
                LocalDateTime start = officeHoursService.shiftFor(a.getDate()).start();
                long after = java.time.Duration.between(start, a.getCheckIn()).toMinutes();
                int limit = payrollCalculationService.bonusLateLimitMinutes();
                if (after <= limit) {
                    int allowed = payrollCalculationService.bonusAllowedLates();
                    YearMonth month = YearMonth.from(a.getDate());
                    long lateSoFar = attendanceRepository.findByUserIdAndDateBetween(a.getUser().getId(), month.atDay(1), a.getDate())
                            .stream().filter(x -> "LATE".equals(x.getStatus())).count();
                    if (lateSoFar <= allowed) return null;
                    return "You checked in at " + a.getCheckIn().format(TIME) + " on " + day + ", after the grace period. "
                            + "This is your " + ordinal(lateSoFar) + " late this month and only " + allowed
                            + (allowed == 1 ? " is" : " are") + " allowed.";
                }
                return "You checked in at " + a.getCheckIn().format(TIME) + " on " + day + ", "
                        + after + " minutes after the " + start.format(TIME) + " shift start. "
                        + "A check-in after " + start.plusMinutes(limit).format(TIME) + " ends the bonus for the month.";
            }
            default:
                return null;
        }
    }

    private static String ordinal(long n) {
        long mod100 = n % 100;
        String suffix = (mod100 >= 11 && mod100 <= 13) ? "th" : switch ((int) (n % 10)) {
            case 1 -> "st";
            case 2 -> "nd";
            case 3 -> "rd";
            default -> "th";
        };
        return n + suffix;
    }

    private String html(User user, String monthName, String reason, BigDecimal amount, YearMonth month) {
        LocalTime start = LocalTime.parse(officeHoursService.get().getWorkdayStart());
        String cutoff = start.plusMinutes(payrollCalculationService.bonusLateLimitMinutes()).format(TIME);
        String name = user.getName() != null ? HtmlUtils.htmlEscape(user.getName()) : "there";
        int allowed = payrollCalculationService.bonusAllowedLates();
        String lateRule = allowed == 0 ? "No late check-in after the grace period"
                : "No more than " + allowed + (allowed == 1 ? " late check-in" : " late check-ins") + " after the grace period";
        String next = month.plusMonths(1).atDay(1).format(DateTimeFormatter.ofPattern("d MMMM", Locale.ENGLISH));
        return """
                <div style="font-family:Arial,Helvetica,sans-serif;max-width:560px;margin:0 auto;color:#1f2937">
                  <div style="background:#111827;color:#fff;padding:18px 22px;border-radius:10px 10px 0 0">
                    <div style="font-size:13px;opacity:.7">JCAT Solutions HRM</div>
                    <div style="font-size:19px;font-weight:bold;margin-top:4px">Punctuality bonus, %s</div>
                  </div>
                  <div style="border:1px solid #e5e7eb;border-top:none;padding:22px;border-radius:0 0 10px 10px">
                    <p style="margin:0 0 14px">Hi %s,</p>
                    <p style="margin:0 0 14px">This month's punctuality bonus of <b>Rs %s</b> will not be added to your %s salary.</p>
                    <div style="background:#fef2f2;border-left:4px solid #dc2626;padding:12px 14px;margin:0 0 18px;border-radius:4px">
                      <div style="font-size:12px;color:#991b1b;font-weight:bold;text-transform:uppercase;margin-bottom:4px">Reason</div>
                      <div>%s</div>
                    </div>
                    <p style="margin:0 0 6px;font-weight:bold">How the bonus works</p>
                    <ul style="margin:0 0 18px;padding-left:20px;line-height:1.6">
                      <li>No absent days in the month</li>
                      <li>No leave of any kind in the month</li>
                      <li>%s</li>
                      <li>Never checking in after %s</li>
                    </ul>
                    <p style="margin:0 0 14px"><b>Think this is a mistake?</b> If the device missed your scan or a time is wrong,
                      ask HR to correct your attendance. Once it is corrected, the bonus is worked out again when payroll is made.</p>
                    <p style="margin:0">You can earn it again from %s. Late time after the grace period is still charged per minute.</p>
                  </div>
                </div>
                """.formatted(monthName, name, String.format("%,.0f", amount), monthName,
                HtmlUtils.htmlEscape(reason), lateRule, cutoff, next);
    }
}
