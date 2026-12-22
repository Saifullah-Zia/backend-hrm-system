package com.hrm.system.service;

import com.hrm.system.config.AppTimeZone;
import com.hrm.system.dto.OfficeHoursDto;
import com.hrm.system.model.Attendance;
import com.hrm.system.model.EmployeeProfile;
import com.hrm.system.model.EmploymentStatus;
import com.hrm.system.model.Role;
import com.hrm.system.model.User;
import com.hrm.system.repository.AttendanceRepository;
import com.hrm.system.repository.UserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Every morning, Admins and Super Admins get one email about yesterday's shift: who was absent,
 * who was late, and who forgot to check out. The same report can be previewed for any date.
 */
@Slf4j
@Service
public class DailyAttendanceSummaryService {

    public static final String NOTIFICATION_TYPE = "ATTENDANCE_SUMMARY";

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy");
    private static final DateTimeFormatter SHORT_DAY = DateTimeFormatter.ofPattern("EEE d MMM");
    private static final DateTimeFormatter DAY_TIME = DateTimeFormatter.ofPattern("EEE d MMM, h:mm a");

    private final AttendanceRepository attendanceRepository;
    private final UserRepository userRepository;
    private final HolidayService holidayService;
    private final OfficeHoursService officeHoursService;
    private final NotificationService notificationService;
    private final EmailService emailService;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    /** Pause between emails: mail providers refuse bursts (Resend allows about 2 per second). */
    private static final long GAP_BETWEEN_EMAILS_MS = 1500;
    /** Waits before the 2nd and 3rd try when an email is refused. */
    private static final long[] RETRY_WAITS_MS = {5_000, 20_000};

    public DailyAttendanceSummaryService(AttendanceRepository attendanceRepository,
                                         UserRepository userRepository,
                                         HolidayService holidayService,
                                         OfficeHoursService officeHoursService,
                                         NotificationService notificationService,
                                         EmailService emailService,
                                         org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.attendanceRepository = attendanceRepository;
        this.userRepository = userRepository;
        this.holidayService = holidayService;
        this.officeHoursService = officeHoursService;
        this.notificationService = notificationService;
        this.emailService = emailService;
    }

    // ── Scheduled: 9 AM, about yesterday's shift (closed and marked at 2:15–2:30 AM) ──

    @Scheduled(cron = "0 0 9 * * *", zone = "Asia/Karachi")
    @Transactional
    public void sendDailySummary() {
        LocalDate shiftDate = LocalDate.now(AppTimeZone.PKT).minusDays(1);
        try {
            Map<String, Object> summary = build(shiftDate);
            if (!(Boolean) summary.get("workingDay")) {
                log.info("No attendance summary for {}: {}", shiftDate, summary.get("dayNote"));
                return;
            }
            sendToAll(summary, "AUTOMATIC", true);
        } catch (Exception e) {
            log.error("Attendance summary for {} failed: {}", shiftDate, e.getMessage(), e);
        }
    }

    /** The "Send to all admins now" button: exactly what the 9 AM job does, for any date. */
    @Transactional
    public List<String> sendToAllNow(LocalDate date) {
        return sendToAll(build(date), "MANUAL", false);
    }

    /** Every active Admin and Super Admin, each email address once. */
    private List<User> recipients() {
        List<User> all = new ArrayList<>(userRepository.findByRole(Role.SUPERADMIN));
        all.addAll(userRepository.findByRole(Role.ADMIN));
        Map<String, User> byEmail = new LinkedHashMap<>();
        for (User u : all) {
            if (!u.isEnabled() || u.isDeactivated() || u.getEmail() == null || u.getEmail().isBlank()) continue;
            byEmail.putIfAbsent(u.getEmail().trim().toLowerCase(), u);
        }
        return new ArrayList<>(byEmail.values());
    }

    private List<String> sendToAll(Map<String, Object> summary, String trigger, boolean notify) {
        LocalDate shiftDate = (LocalDate) summary.get("date");
        List<User> people = recipients();
        String subject = "AUTOMATIC".equals(trigger) ? "Morning report: " + subject(summary) : subject(summary);
        String html = html(summary);
        if (notify) {
            String note = notificationText(summary);
            for (User user : people) {
                try {
                    notificationService.createNotification(user.getId(), note, NOTIFICATION_TYPE, null, null);
                } catch (Exception e) {
                    log.warn("Attendance summary notification for user {} failed: {}", user.getId(), e.getMessage());
                }
            }
        }
        List<String> emails = people.stream().map(u -> u.getEmail().trim()).toList();
        String runId = java.util.UUID.randomUUID().toString();
        Runnable send = () -> java.util.concurrent.CompletableFuture.runAsync(
                () -> deliver(runId, trigger, shiftDate, emails, subject, html));
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void afterCommit() { send.run(); }
                    });
        } else {
            send.run();
        }
        return emails;
    }

    /** One email at a time, with a pause between them and up to 3 tries each. Every result is saved. */
    private void deliver(String runId, String trigger, LocalDate shiftDate, List<String> emails, String subject, String html) {
        int ok = 0;
        for (int i = 0; i < emails.size(); i++) {
            String to = emails.get(i);
            if (i > 0) pause(GAP_BETWEEN_EMAILS_MS);
            String error = null;
            int attempts = 0;
            for (; attempts <= RETRY_WAITS_MS.length; attempts++) {
                if (attempts > 0) pause(RETRY_WAITS_MS[attempts - 1]);
                try {
                    emailService.sendHtmlMessage(to, subject, html);
                    error = null;
                    break;
                } catch (Exception e) {
                    error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    log.warn("Attendance summary email to {} failed (try {}): {}", to, attempts + 1, error);
                }
            }
            if (error == null) ok++;
            record(runId, trigger, shiftDate, to, error, Math.min(attempts + 1, RETRY_WAITS_MS.length + 1));
        }
        log.info("Attendance summary for {} ({}): {} of {} emails sent", shiftDate, trigger, ok, emails.size());
    }

    private static void pause(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void record(String runId, String trigger, LocalDate shiftDate, String email, String error, int tries) {
        try {
            String shortError = error == null ? null : error.length() > 500 ? error.substring(0, 500) : error;
            jdbc.update("INSERT INTO daily_summary_email_log (run_id, run_trigger, shift_date, recipient, sent_ok, error, tries, sent_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    runId, trigger, shiftDate, email, error == null, shortError, tries, LocalDateTime.now(AppTimeZone.PKT));
        } catch (Exception e) {
            log.warn("Could not save attendance summary email result: {}", e.getMessage());
        }
    }

    /** The newest automatic and manual send, with each recipient's result. */
    public Map<String, Object> lastRuns() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String trigger : new String[]{"AUTOMATIC", "MANUAL"}) {
            try {
                List<Map<String, Object>> rows = jdbc.queryForList("""
                        SELECT recipient, sent_ok, error, tries, sent_at, shift_date FROM daily_summary_email_log
                        WHERE run_id = (SELECT run_id FROM daily_summary_email_log WHERE run_trigger = ?
                                        ORDER BY sent_at DESC LIMIT 1)
                        ORDER BY sent_at
                        """, trigger);
                if (rows.isEmpty()) continue;
                Map<String, Object> run = new LinkedHashMap<>();
                run.put("sentAt", String.valueOf(rows.get(rows.size() - 1).get("sent_at")));
                run.put("shiftDate", String.valueOf(rows.get(0).get("shift_date")));
                List<Map<String, Object>> results = new ArrayList<>();
                for (Map<String, Object> r : rows) {
                    Map<String, Object> x = new LinkedHashMap<>();
                    x.put("email", r.get("recipient"));
                    x.put("ok", r.get("sent_ok"));
                    x.put("error", r.get("error"));
                    x.put("tries", r.get("tries"));
                    results.add(x);
                }
                run.put("results", results);
                out.put(trigger.toLowerCase(), run);
            } catch (Exception e) {
                log.warn("Could not read attendance summary email results: {}", e.getMessage());
            }
        }
        return out;
    }

    /** Sends the report for one date to one person (the "Email it to me" button). */
    @Transactional(readOnly = true)
    public void emailTo(User user, LocalDate date) {
        Map<String, Object> summary = build(date);
        emailService.sendHtmlMessage(user.getEmail(), subject(summary), html(summary));
    }

    // ── The report ───────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Map<String, Object> build(LocalDate date) {
        OfficeHoursDto hours = officeHoursService.get();
        LocalTime shiftStart = LocalTime.parse(hours.getWorkdayStart());

        Map<String, Object> s = new LinkedHashMap<>();
        s.put("date", date);
        s.put("shiftStart", shiftStart.toString());
        s.put("graceMinutes", hours.getGraceMinutes());

        DayOfWeek dow = date.getDayOfWeek();
        boolean weekend = dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY;
        boolean holiday = !weekend && holidayService.isHoliday(date);
        s.put("workingDay", !weekend && !holiday);
        s.put("dayNote", weekend ? "Weekend" : holiday ? "Holiday" : null);

        // Employees whose attendance is tracked (the absence job skips Admins and Super Admins).
        Map<Long, User> tracked = new HashMap<>();
        for (User u : userRepository.findByRole(Role.EMPLOYEE)) {
            if (!u.isEnabled()) continue;
            EmployeeProfile p = u.getEmployeeProfile();
            if (p != null && p.getEmploymentStatus() != null && p.getEmploymentStatus() != EmploymentStatus.ACTIVE) continue;
            tracked.put(u.getId(), u);
        }

        List<Map<String, Object>> late = new ArrayList<>();
        List<Map<String, Object>> absent = new ArrayList<>();
        List<Map<String, Object>> forgot = new ArrayList<>();
        List<Map<String, Object>> onLeave = new ArrayList<>();
        // Check-in times that do not belong to this shift (e.g. a morning scan saved as a check-in
        // before the shift clock fix). HR should look at these and correct them.
        List<Map<String, Object>> oddCheckIn = new ArrayList<>();
        int present = 0;
        Map<Long, Boolean> seen = new HashMap<>();

        for (Attendance a : attendanceRepository.findByDateBetween(date, date)) {
            User u = a.getUser();
            if (u == null || !tracked.containsKey(u.getId())) continue;
            seen.put(u.getId(), true);
            String status = a.getStatus() == null ? "" : a.getStatus().toUpperCase();
            switch (status) {
                case "PRESENT" -> present++;
                case "LATE" -> {
                    present++;
                    Map<String, Object> row = person(u);
                    row.put("checkIn", time(a.getCheckIn()));
                    if (a.getCheckIn() != null) {
                        LocalDateTime start = date.atTime(shiftStart);
                        long minutes = Duration.between(start, a.getCheckIn()).toMinutes();
                        if (minutes > 0) row.put("minutesLate", minutes);
                    }
                    late.add(row);
                }
                case "ABSENT" -> absent.add(person(u));
                case "ON_LEAVE", "UNPAID_LEAVE" -> {
                    Map<String, Object> row = person(u);
                    row.put("unpaid", "UNPAID_LEAVE".equals(status));
                    onLeave.add(row);
                }
                default -> { /* HOLIDAY etc. */ }
            }
            if (a.getCheckIn() != null && !officeHoursService.shiftDateFor(a.getCheckIn()).equals(date)) {
                Map<String, Object> row = person(u);
                row.put("checkIn", a.getCheckIn().format(DAY_TIME));
                row.put("status", status);
                oddCheckIn.add(row);
            }
            if (Boolean.TRUE.equals(a.getAutoCheckedOut())) {
                Map<String, Object> row = person(u);
                row.put("checkIn", time(a.getCheckIn()));
                forgot.add(row);
            }
        }

        List<Map<String, Object>> noRecord = new ArrayList<>();
        if ((Boolean) s.get("workingDay")) {
            tracked.values().stream().filter(u -> !seen.containsKey(u.getId())).forEach(u -> noRecord.add(person(u)));
        }

        Comparator<Map<String, Object>> byName = Comparator.comparing(r -> String.valueOf(r.get("name")).toLowerCase());
        late.sort(Comparator.comparing((Map<String, Object> r) -> -((Number) r.getOrDefault("minutesLate", 0L)).longValue()).thenComparing(byName));
        absent.sort(byName);
        forgot.sort(byName);
        onLeave.sort(byName);
        noRecord.sort(byName);
        oddCheckIn.sort(byName);

        s.put("employees", tracked.size());
        s.put("present", present);
        s.put("late", late);
        s.put("absent", absent);
        s.put("forgotCheckOut", forgot);
        s.put("onLeave", onLeave);
        s.put("noRecord", noRecord);
        s.put("oddCheckIn", oddCheckIn);
        return s;
    }

    private static Map<String, Object> person(User u) {
        EmployeeProfile p = u.getEmployeeProfile();
        String name = u.getName();
        String team = null;
        if (p != null) {
            String full = ((p.getFirstName() == null ? "" : p.getFirstName()) + " "
                    + (p.getLastName() == null ? "" : p.getLastName())).trim();
            if (!full.isEmpty()) name = full;
            if (p.getDepartment() != null) team = p.getDepartment().getName();
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("userId", u.getId());
        row.put("name", name);
        row.put("team", team);
        return row;
    }

    private static String time(LocalDateTime t) {
        return t == null ? null : t.format(TIME);
    }

    // ── Email ────────────────────────────────────────────────────────────────

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Map<String, Object> s, String key) {
        return (List<Map<String, Object>>) s.getOrDefault(key, List.of());
    }

    String subject(Map<String, Object> s) {
        LocalDate date = (LocalDate) s.get("date");
        if (!(Boolean) s.get("workingDay")) {
            return "Attendance, " + date.format(SHORT_DAY) + " (" + s.get("dayNote") + ")";
        }
        List<String> parts = new ArrayList<>();
        int absent = list(s, "absent").size();
        int late = list(s, "late").size();
        int forgot = list(s, "forgotCheckOut").size();
        if (absent > 0) parts.add(absent + " absent");
        if (late > 0) parts.add(late + " late");
        if (forgot > 0) parts.add(forgot + " forgot check-out");
        return "Attendance, " + date.format(SHORT_DAY) + ": " + (parts.isEmpty() ? "everyone on time ✓" : String.join(", ", parts));
    }

    String notificationText(Map<String, Object> s) {
        LocalDate date = (LocalDate) s.get("date");
        return "📊 Attendance " + date.format(SHORT_DAY) + ": " + s.get("present") + " present, "
                + list(s, "late").size() + " late, " + list(s, "absent").size() + " absent, "
                + list(s, "forgotCheckOut").size() + " forgot check-out.";
    }

    String html(Map<String, Object> s) {
        LocalDate date = (LocalDate) s.get("date");
        StringBuilder b = new StringBuilder();
        b.append("<!DOCTYPE html><html><body style=\"margin:0;background:#f4f5f7;font-family:Arial,Helvetica,sans-serif;color:#1f2937\">")
         .append("<div style=\"max-width:620px;margin:0 auto;padding:24px 16px\">")
         .append("<div style=\"background:#ffffff;border-radius:12px;overflow:hidden;border:1px solid #e5e7eb\">")
         .append("<div style=\"background:#111327;color:#ffffff;padding:20px 24px\">")
         .append("<div style=\"font-size:12px;letter-spacing:.08em;text-transform:uppercase;color:#ff4fa3\">Daily attendance</div>")
         .append("<div style=\"font-size:20px;font-weight:bold;margin-top:4px\">").append(esc(date.format(DAY))).append("</div>")
         .append("<div style=\"font-size:13px;color:#b8bccf;margin-top:4px\">Shift start ")
         .append(esc(LocalTime.parse((String) s.get("shiftStart")).format(TIME)))
         .append(" · ").append(s.get("graceMinutes")).append(" min grace</div></div>")
         .append("<div style=\"padding:20px 24px\">");

        if (!(Boolean) s.get("workingDay")) {
            b.append("<p>").append(esc(String.valueOf(s.get("dayNote")))).append(": no shift was expected.</p>");
        } else {
            b.append("<table role=\"presentation\" width=\"100%\" style=\"border-collapse:separate;border-spacing:6px;margin:0 -6px 8px\"><tr>")
             .append(stat("Present", String.valueOf(s.get("present")), "#047857"))
             .append(stat("Late", String.valueOf(list(s, "late").size()), "#b45309"))
             .append(stat("Absent", String.valueOf(list(s, "absent").size()), "#b91c1c"))
             .append(stat("Forgot check-out", String.valueOf(list(s, "forgotCheckOut").size()), "#6d28d9"))
             .append("</tr></table>");

            section(b, "Absent", "#b91c1c", list(s, "absent"), r -> "");
            section(b, "Late", "#b45309", list(s, "late"), r -> "checked in " + r.get("checkIn")
                    + (r.get("minutesLate") != null ? " · " + r.get("minutesLate") + " min after shift start" : ""));
            section(b, "Forgot to check out", "#6d28d9", list(s, "forgotCheckOut"),
                    r -> (r.get("checkIn") != null ? "checked in " + r.get("checkIn") : "check-in time missing") + " · closed automatically");
            section(b, "On leave", "#0369a1", list(s, "onLeave"), r -> Boolean.TRUE.equals(r.get("unpaid")) ? "unpaid" : "");
            section(b, "No attendance record", "#4b5563", list(s, "noRecord"), r -> "check this person's attendance");
            section(b, "Check-in time looks wrong", "#be123c", list(s, "oddCheckIn"),
                    r -> "check-in saved as " + r.get("checkIn") + ", outside this shift");

            if (list(s, "absent").isEmpty() && list(s, "late").isEmpty() && list(s, "forgotCheckOut").isEmpty()) {
                b.append("<p style=\"color:#047857;font-weight:bold\">Everyone was on time and checked out. ✓</p>");
            }
        }
        b.append("<p style=\"font-size:12px;color:#6b7280;margin-top:20px\">Wrong record? Correct it in HRM → Attendance. ")
         .append("Late arrivals and absences affect payroll deductions.</p>")
         .append("</div></div><p style=\"text-align:center;font-size:11px;color:#9ca3af\">JCAT Solutions HRM · sent every morning to Admins and Super Admins</p>")
         .append("</div></body></html>");
        return b.toString();
    }

    private static String stat(String label, String value, String colour) {
        return "<td style=\"background:#f9fafb;border:1px solid #e5e7eb;border-radius:8px;padding:10px;text-align:center\">"
                + "<div style=\"font-size:22px;font-weight:bold;color:" + colour + "\">" + esc(value) + "</div>"
                + "<div style=\"font-size:11px;color:#6b7280;text-transform:uppercase\">" + esc(label) + "</div></td>";
    }

    private static void section(StringBuilder b, String title, String colour, List<Map<String, Object>> rows,
                                java.util.function.Function<Map<String, Object>, String> detail) {
        if (rows.isEmpty()) return;
        b.append("<h3 style=\"font-size:14px;margin:20px 0 6px;color:").append(colour).append("\">")
         .append(esc(title)).append(" (").append(rows.size()).append(")</h3>")
         .append("<table role=\"presentation\" width=\"100%\" style=\"border-collapse:collapse;font-size:14px\">");
        for (Map<String, Object> r : rows) {
            String extra = detail.apply(r);
            b.append("<tr><td style=\"padding:6px 0;border-bottom:1px solid #f0f0f0\"><strong>")
             .append(esc(String.valueOf(r.get("name")))).append("</strong>");
            if (r.get("team") != null) b.append(" <span style=\"color:#9ca3af\">· ").append(esc(String.valueOf(r.get("team")))).append("</span>");
            b.append("</td><td style=\"padding:6px 0;border-bottom:1px solid #f0f0f0;text-align:right;color:#6b7280;font-size:13px\">")
             .append(esc(extra)).append("</td></tr>");
        }
        b.append("</table>");
    }

    private static String esc(String v) {
        return v == null ? "" : HtmlUtils.htmlEscape(v, "UTF-8");
    }
}
