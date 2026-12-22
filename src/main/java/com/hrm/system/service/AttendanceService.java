package com.hrm.system.service;

import com.hrm.system.config.AppTimeZone;
import com.hrm.system.dto.AttendanceDto;
import com.hrm.system.dto.AttendanceSummaryDto;
import com.hrm.system.dto.ManualAttendanceResultDto;
import com.hrm.system.model.*;
import com.hrm.system.repository.AttendanceRepository;
import com.hrm.system.repository.AttendanceSummaryRepository;
import com.hrm.system.repository.LeaveRepository;
import com.hrm.system.repository.PayrollPeriodRepository;
import com.hrm.system.repository.UserRepository;
import jakarta.persistence.EntityNotFoundException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.core.Authentication;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import com.hrm.system.service.OfficeHoursService;

import java.time.*;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

@Service
public class AttendanceService {

    private final AttendanceRepository attendanceRepository;
    private final UserRepository       userRepository;
    private final OfficeHoursService   officeHoursService;
    private final AttendanceSummaryRepository attendanceSummaryRepository;
    private final PayrollPeriodRepository payrollPeriodRepository;
    private final LeaveRepository      leaveRepository;
    private final LeaveBalanceService  leaveBalanceService;
    private final HolidayService       holidayService;

    public AttendanceService(AttendanceRepository attendanceRepository,
                             UserRepository userRepository,
                             OfficeHoursService officeHoursService,
                             AttendanceSummaryRepository attendanceSummaryRepository,
                             PayrollPeriodRepository payrollPeriodRepository,
                             LeaveRepository leaveRepository,
                             LeaveBalanceService leaveBalanceService,
                             HolidayService holidayService) {
        this.attendanceRepository = attendanceRepository;
        this.userRepository       = userRepository;
        this.officeHoursService   = officeHoursService;
        this.attendanceSummaryRepository = attendanceSummaryRepository;
        this.payrollPeriodRepository = payrollPeriodRepository;
        this.leaveRepository      = leaveRepository;
        this.leaveBalanceService  = leaveBalanceService;
        this.holidayService       = holidayService;
    }

    // ── Admin: manual record creation ────────────────────────────────────────

    @Transactional
    public AttendanceDto save(AttendanceDto dto) {
        if (dto.getUserId() == null) {
            throw new IllegalArgumentException("userId must not be null");
        }

        User user = userRepository.findById(dto.getUserId())
                .orElseThrow(() -> new EntityNotFoundException(
                        "User not found with id: " + dto.getUserId()));

        LocalDate targetDate = dto.getDate();
        if (targetDate == null && dto.getCheckIn() != null) {
            targetDate = officeHoursService.shiftDateFor(dto.getCheckIn());
        }
        if (targetDate == null) {
            targetDate = LocalDate.now(AppTimeZone.PKT);
        }

        // Check if an attendance record already exists for this user and date (e.g. ABSENT placeholder)
        Optional<Attendance> existingOpt = attendanceRepository.findByUserIdAndDate(user.getId(), targetDate);
        Attendance attendance = existingOpt.orElseGet(Attendance::new);

        String oldStatus = attendance.getStatus();
        attendance.setUser(user);
        attendance.setDate(targetDate);

        // Times are Pakistan time. The form sends the shift date with each time, so an
        // after-midnight time (e.g. 02:00) is moved onto the next calendar day.
        if (dto.getCheckIn() != null) {
            LocalDateTime checkIn = officeHoursService.placeInShift(targetDate, dto.getCheckIn());
            attendance.setCheckIn(checkIn);
            attendance.setStatus(officeHoursService.calculateStatus(targetDate, checkIn));
        } else {
            attendance.setStatus(dto.getStatus() != null ? dto.getStatus() : (oldStatus != null ? oldStatus : "ABSENT"));
        }

        if (dto.getCheckOut() != null) {
            attendance.setCheckOut(checkOutAfter(attendance.getCheckIn(),
                    officeHoursService.placeInShift(targetDate, dto.getCheckOut())));
        }

        Attendance saved = attendanceRepository.save(attendance);

        // Adjust leave balance if status transitioned to/from ON_LEAVE
        String newStatus = saved.getStatus();
        int year = saved.getDate() != null ? saved.getDate().getYear() : LocalDate.now().getYear();

        if (!"ON_LEAVE".equalsIgnoreCase(oldStatus) && "ON_LEAVE".equalsIgnoreCase(newStatus)) {
            String category = (dto.getLeaveType() != null && !dto.getLeaveType().isBlank())
                    ? dto.getLeaveType().toUpperCase()
                    : "CASUAL";
            leaveBalanceService.deductDirectUsedDays(user.getId(), category, 1, year);
        } else if ("ON_LEAVE".equalsIgnoreCase(oldStatus) && !"ON_LEAVE".equalsIgnoreCase(newStatus)) {
            String category = (dto.getLeaveType() != null && !dto.getLeaveType().isBlank())
                    ? dto.getLeaveType().toUpperCase()
                    : "CASUAL";
            leaveBalanceService.refundDirectUsedDays(user.getId(), category, 1, year);
        }

        return mapToDto(saved);
    }

    // ── Employee: secure check-in (server stamps time) ───────────────────────

    @Transactional
    public AttendanceDto checkIn(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new EntityNotFoundException("User not found: " + userId));

        if (!user.isWebCheckInAllowed()) {
            throw new IllegalStateException("Web check-in is not enabled for your account. Please use the biometric device.");
        }

        // Current time in PKT — employee cannot manipulate this
        LocalDateTime now = ZonedDateTime.now(AppTimeZone.PKT).toLocalDateTime().withNano(0);
        LocalDate shiftDate = officeHoursService.shiftDateFor(now);

        // One check-in per shift (only if a real check-in was already recorded)
        Optional<Attendance> existingOpt = attendanceRepository.findByUserIdAndDate(userId, shiftDate);
        if (existingOpt.isPresent() && existingOpt.get().getCheckIn() != null) {
            throw new IllegalStateException("Already checked in for this shift");
        }

        Attendance attendance = existingOpt.orElseGet(Attendance::new);
        attendance.setUser(user);
        attendance.setDate(shiftDate);
        attendance.setCheckIn(now);  // stored as PKT
        attendance.setStatus(officeHoursService.calculateStatus(shiftDate, now));

        return mapToDto(attendanceRepository.save(attendance));
    }

    // ── Employee: secure check-out (server stamps time) ──────────────────────

    @Transactional
    public AttendanceDto checkOut(Long userId) {
        ZonedDateTime nowPKT   = ZonedDateTime.now(AppTimeZone.PKT);
        System.out.println("checkOut called for user ID: " + userId + ", current PKT time: " + nowPKT);

        // Find the most recent attendance record with a REAL check-in and no
        // check-out yet. Must require checkIn != null — otherwise a leave day
        // placeholder (checkIn == null, checkOut == null) can sort ahead of a
        // genuine open punch and get a phantom checkout stamped on it instead.
        Attendance attendance = attendanceRepository
                .findFirstByUserIdAndCheckInIsNotNullAndCheckOutIsNullOrderByCheckInDesc(userId)
                .orElseThrow(() -> new EntityNotFoundException(
                        "No pending check-in found. Please check in first."));
        System.out.println("Found attendance record for user ID: " + userId + ", check-in time: " + attendance.getCheckIn() + ", date: " + attendance.getDate());

        if (!attendance.getUser().isWebCheckInAllowed()) {
            throw new IllegalStateException("Web check-out is not enabled for your account. Please use the biometric device.");
        }

        if (attendance.getCheckOut() != null) {
            System.out.println("User ID: " + userId + " already checked out at: " + attendance.getCheckOut());
            throw new IllegalStateException("Already checked out");
        }

        attendance.setCheckOut(nowPKT.toLocalDateTime());
        System.out.println("Setting check-out time for user ID: " + userId + " to: " + nowPKT.toLocalDateTime());
        return mapToDto(attendanceRepository.save(attendance));
    }

    // ── Biometric device: one scan ───────────────────────────────────────────
    // Called by the Hikvision webhook (no web-access guard: biometric employees have
    // webCheckInAllowed = false). The scan is filed under the shift it belongs to:
    // the first scan of a shift is the check-in, any later scan is the check-out
    // (the latest one wins, and a real scan replaces an automatic check-out).

    /** Scans this close to the check-in are the same finger placed twice. */
    private static final int REPEAT_SCAN_MINUTES = 2;

    @Transactional
    public String recordBiometricScan(Long userId, ZonedDateTime scanTime) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new EntityNotFoundException("User not found: " + userId));
        LocalDateTime at = scanTime.withZoneSameInstant(AppTimeZone.PKT).toLocalDateTime().withNano(0);
        LocalDate shiftDate = officeHoursService.shiftDateFor(at);

        Optional<Attendance> existingOpt = attendanceRepository.findByUserIdAndDate(userId, shiftDate);
        if (existingOpt.isEmpty() || existingOpt.get().getCheckIn() == null) {
            Attendance attendance = existingOpt.orElseGet(Attendance::new);
            attendance.setUser(user);
            attendance.setDate(shiftDate);
            attendance.setCheckIn(at);
            attendance.setStatus(officeHoursService.calculateStatus(shiftDate, at));
            attendanceRepository.save(attendance);
            System.out.println("Biometric check-in: user " + userId + " at " + at + " for shift " + shiftDate + " (" + attendance.getStatus() + ")");
            return "Check-in recorded (" + attendance.getStatus() + ")";
        }

        Attendance attendance = existingOpt.get();
        if (!at.isAfter(attendance.getCheckIn().plusMinutes(REPEAT_SCAN_MINUTES))) {
            return "Ignored: repeat of the check-in scan";
        }
        boolean automatic = Boolean.TRUE.equals(attendance.getAutoCheckedOut());
        if (attendance.getCheckOut() != null && !automatic && !at.isAfter(attendance.getCheckOut())) {
            return "Ignored: earlier than the recorded check-out";
        }
        attendance.setCheckOut(at);
        attendanceRepository.save(attendance);
        System.out.println("Biometric check-out: user " + userId + " at " + at + " for shift " + shiftDate);
        return "Check-out recorded";
    }

    // ── HR: move many records' times at once (e.g. a device clock that was wrong) ─

    /**
     * Moves the check-in (and a scanned check-out) of records on one shift date by the same
     * number of minutes, and works out PRESENT or LATE again. With dryRun nothing is saved and
     * every record of the date is returned, so HR can see the result before applying it.
     * A record is only changed if its new check-in belongs to that shift.
     */
    @Transactional
    public Map<String, Object> bulkAdjustTimes(LocalDate date, List<Long> ids, int minutes, boolean dryRun) {
        if (date == null) throw new IllegalArgumentException("Choose a date.");
        if (Math.abs(minutes) > 24 * 60) throw new IllegalArgumentException("Move times by at most 24 hours.");
        java.util.Set<Long> chosen = ids == null ? java.util.Set.of() : new java.util.HashSet<>(ids);

        List<Map<String, Object>> rows = new java.util.ArrayList<>();
        int applied = 0, skipped = 0;
        List<Attendance> records = attendanceRepository.findByDateBetween(date, date).stream()
                .filter(a -> a.getCheckIn() != null)
                .sorted(java.util.Comparator.comparing(a -> displayName(a.getUser()).toLowerCase()))
                .collect(Collectors.toList());

        for (Attendance a : records) {
            LocalDateTime newIn = a.getCheckIn().plusMinutes(minutes);
            boolean automaticOut = Boolean.TRUE.equals(a.getAutoCheckedOut());
            // An automatic check-out was set by HRM's own clock, so it is already right.
            LocalDateTime newOut = a.getCheckOut() == null ? null : automaticOut ? a.getCheckOut() : a.getCheckOut().plusMinutes(minutes);
            String status = a.getStatus() == null ? "" : a.getStatus().toUpperCase();
            boolean timed = status.equals("PRESENT") || status.equals("LATE");
            String newStatus = timed ? officeHoursService.calculateStatus(date, newIn) : a.getStatus();

            String problem = null;
            if (!officeHoursService.shiftDateFor(newIn).equals(date)) {
                problem = "New check-in would not belong to this shift";
            } else if (newOut != null && !newOut.isAfter(newIn)) {
                problem = "Check-out would be before check-in";
            }

            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("id", a.getId());
            row.put("userId", a.getUser().getId());
            row.put("name", displayName(a.getUser()));
            row.put("checkIn", a.getCheckIn());
            row.put("checkOut", a.getCheckOut());
            row.put("autoCheckOut", automaticOut);
            row.put("status", a.getStatus());
            row.put("newCheckIn", newIn);
            row.put("newCheckOut", newOut);
            row.put("newStatus", newStatus);
            row.put("looksWrong", !officeHoursService.shiftDateFor(a.getCheckIn()).equals(date));
            row.put("problem", problem);
            rows.add(row);

            if (dryRun || !chosen.contains(a.getId())) continue;
            if (problem != null) { skipped++; continue; }
            a.setCheckIn(newIn);
            if (newOut != null && !automaticOut) a.setCheckOut(newOut);
            if (timed) a.setStatus(newStatus);
            attendanceRepository.save(a);
            applied++;
        }

        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("date", date);
        result.put("minutes", minutes);
        result.put("shiftStart", officeHoursService.shiftFor(date).start());
        result.put("suggestedMinutes", suggestedMove(date, records));
        result.put("rows", rows);
        result.put("applied", applied);
        result.put("skipped", skipped);
        if (!dryRun) {
            System.out.println("Bulk time fix for shift " + date + ": moved " + applied + " record(s) by " + minutes + " min, skipped " + skipped);
        }
        return result;
    }

    /**
     * How far the wrong check-ins probably need to move: from their middle time to the shift
     * start, rounded to whole hours (a wrong device clock is off by whole hours). Null when no
     * record looks wrong.
     */
    private Integer suggestedMove(LocalDate date, List<Attendance> records) {
        List<LocalDateTime> wrong = records.stream()
                .map(Attendance::getCheckIn)
                .filter(t -> !officeHoursService.shiftDateFor(t).equals(date))
                .sorted()
                .collect(Collectors.toList());
        if (wrong.isEmpty()) return null;
        LocalDateTime middle = wrong.get(wrong.size() / 2);
        long minutes = java.time.Duration.between(middle, officeHoursService.shiftFor(date).start()).toMinutes();
        long hours = Math.round(minutes / 60.0);
        if (hours == 0 || Math.abs(hours) > 24) return null;
        return (int) (hours * 60);
    }

    private static String displayName(User u) {
        if (u == null) return "";
        EmployeeProfile p = u.getEmployeeProfile();
        if (p != null) {
            String full = ((p.getFirstName() == null ? "" : p.getFirstName()) + " " + (p.getLastName() == null ? "" : p.getLastName())).trim();
            if (!full.isEmpty()) return full;
        }
        return u.getName() == null ? "" : u.getName();
    }

    /** A check-out typed with only a time of day can land before the check-in; then it is the next day. */
    private static LocalDateTime checkOutAfter(LocalDateTime checkIn, LocalDateTime checkOut) {
        if (checkIn != null && checkOut != null && !checkOut.isAfter(checkIn)) {
            return checkOut.plusDays(1);
        }
        return checkOut;
    }



    @Transactional
    public AttendanceDto adminUpdate(Long id, AttendanceDto dto, Authentication auth) {
        // Only ADMIN / SUPERADMIN can call this
        boolean isAdmin = auth.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN")
                        || a.getAuthority().equals("ROLE_SUPERADMIN"));
        if (!isAdmin) {
            throw new SecurityException("Only admins can edit attendance records");
        }

        Attendance attendance = attendanceRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Attendance not found: " + id));

        String oldStatus = attendance.getStatus();
        String newStatus = dto.getStatus() != null ? dto.getStatus() : oldStatus;
        int year = attendance.getDate() != null ? attendance.getDate().getYear() : LocalDate.now().getYear();

        if (dto.getDate()   != null) attendance.setDate(dto.getDate());
        if (dto.getStatus() != null) attendance.setStatus(dto.getStatus());

        if (dto.getCheckIn() != null) {
            attendance.setCheckIn(officeHoursService.placeInShift(attendance.getDate(), dto.getCheckIn()));
        }
        if (dto.getCheckOut() != null) {
            attendance.setCheckOut(checkOutAfter(attendance.getCheckIn(),
                    officeHoursService.placeInShift(attendance.getDate(), dto.getCheckOut())));
        }

        Attendance saved = attendanceRepository.save(attendance);

        // Adjust leave balance if status transitioned to/from ON_LEAVE
        if (!"ON_LEAVE".equalsIgnoreCase(oldStatus) && "ON_LEAVE".equalsIgnoreCase(newStatus)) {
            String category = (dto.getLeaveType() != null && !dto.getLeaveType().isBlank())
                    ? dto.getLeaveType().toUpperCase()
                    : "CASUAL";
            leaveBalanceService.deductDirectUsedDays(saved.getUser().getId(), category, 1, year);
        } else if ("ON_LEAVE".equalsIgnoreCase(oldStatus) && !"ON_LEAVE".equalsIgnoreCase(newStatus)) {
            String category = (dto.getLeaveType() != null && !dto.getLeaveType().isBlank())
                    ? dto.getLeaveType().toUpperCase()
                    : "CASUAL";
            leaveBalanceService.refundDirectUsedDays(saved.getUser().getId(), category, 1, year);
        }

        return mapToDto(saved);
    }

    // ── Queries ───────────────────────────────────────────────────────────────

    /** HR attendance screens load a date range instead of the full history. */
    public List<AttendanceDto> getRange(LocalDate start, LocalDate end) {
        if (end.isBefore(start)) {
            throw new IllegalArgumentException("End date cannot be before start date.");
        }
        if (start.plusDays(MAX_RANGE_DAYS).isBefore(end)) {
            throw new IllegalArgumentException("Date range cannot be longer than " + MAX_RANGE_DAYS + " days.");
        }
        return attendanceRepository.findByDateBetween(start, end)
                .stream().map(this::mapToDto).collect(Collectors.toList());
    }

    private static final int MAX_RANGE_DAYS = 400;

    @Transactional(readOnly = true)
    public List<AttendanceDto> getAll() {
        return attendanceRepository.findAll()
                .stream().map(this::mapToDto).collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public AttendanceDto.PageResponse getAllPaginated(int page, int size, String sortBy, String sortDir) {
        Sort sort = sortDir.equalsIgnoreCase("desc")
                ? Sort.by(sortBy).descending() : Sort.by(sortBy).ascending();
        Pageable pageable = com.hrm.system.util.PageLimits.of(page, size, sort);
        Page<Attendance> result = attendanceRepository.findAll(pageable);
        List<AttendanceDto> content = result.getContent().stream()
                .map(this::mapToDto).collect(Collectors.toList());
        return new AttendanceDto.PageResponse(content, result.getNumber(), result.getSize(),
                result.getTotalElements(), result.getTotalPages(), result.isLast());
    }

    @Transactional(readOnly = true)
    public AttendanceDto.PageResponse getUserPaginated(Long userId, int page, int size,
                                                       String sortBy, String sortDir) {
        if (!userRepository.existsById(userId)) {
            throw new EntityNotFoundException("User not found with id: " + userId);
        }
        Sort sort = sortDir.equalsIgnoreCase("desc")
                ? Sort.by(sortBy).descending() : Sort.by(sortBy).ascending();
        Pageable pageable = com.hrm.system.util.PageLimits.of(page, size, sort);
        Page<Attendance> result = attendanceRepository.findByUserId(userId, pageable);
        List<AttendanceDto> content = result.getContent().stream()
                .map(this::mapToDto).collect(Collectors.toList());
        return new AttendanceDto.PageResponse(content, result.getNumber(), result.getSize(),
                result.getTotalElements(), result.getTotalPages(), result.isLast());
    }

    public AttendanceDto getById(Long id) {
        return mapToDto(attendanceRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Attendance not found: " + id)));
    }

    @Transactional
    public void delete(Long id) {
        Attendance attendance = attendanceRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Attendance not found: " + id));

        if ("ON_LEAVE".equalsIgnoreCase(attendance.getStatus())) {
            int year = attendance.getDate() != null ? attendance.getDate().getYear() : LocalDate.now().getYear();
            leaveBalanceService.refundDirectUsedDays(attendance.getUser().getId(), "CASUAL", 1, year);
        }

        attendanceRepository.deleteById(id);
    }

    // ── Mappers ───────────────────────────────────────────────────────────────

    private AttendanceDto mapToDto(Attendance entity) {
        AttendanceDto dto = new AttendanceDto();
        dto.setId(entity.getId());
        dto.setDate(entity.getDate());
        dto.setStatus(entity.getStatus());
        dto.setCheckIn(entity.getCheckIn());
        dto.setCheckOut(entity.getCheckOut());
        if (entity.getUser() != null) dto.setUserId(entity.getUser().getId());
        return dto;
    }

    // ── Leave Integration Helpers ─────────────────────────────────────────────

    /**
     * Creates or updates the attendance record for an approved leave day.
     *
     * IMPORTANT: this method is called from LeaveService.approveLeave() for every
     * day in the leave range. It must NOT blindly skip when a record already exists,
     * because the nightly "mark absent" job may have already created an ABSENT
     * placeholder for that date before the leave got approved (e.g. leave approved
     * late, or the absent job ran while a request was still PENDING).
     *
     * Rule:
     *  - If the employee actually checked in (checkIn != null) → never touch it,
     *    a real check-in always wins.
     *  - Otherwise (no record, or a placeholder ABSENT/other record with no check-in)
     *    → set/overwrite the status with the leave status (ON_LEAVE / UNPAID_LEAVE).
     */
    @Transactional
    public void createOrUpdateAttendanceForLeave(Long userId, LocalDate date, String status) {
        Optional<Attendance> existing = attendanceRepository.findByUserIdAndDate(userId, date);

        if (existing.isPresent()) {
            Attendance attendance = existing.get();

            // Don't override a real check-in — employee actually showed up.
            if (attendance.getCheckIn() != null) {
                return;
            }

            // Safe to overwrite a no-check-in placeholder (e.g. stale ABSENT record)
            // with the correct leave status.
            attendance.setStatus(status);
            attendanceRepository.save(attendance);
            return;
        }

        // No record yet — create a fresh one for the leave day.
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new EntityNotFoundException("User not found: " + userId));

        Attendance attendance = new Attendance();
        attendance.setUser(user);
        attendance.setDate(date);
        attendance.setStatus(status);
        attendanceRepository.save(attendance);
    }

    @Transactional
    public void markHolidayIfNoRecord(Long userId, LocalDate date) {
        // Only mark holiday if no attendance record exists
        Optional<Attendance> existing = attendanceRepository.findByUserIdAndDate(userId, date);
        if (existing.isPresent()) {
            // Don't override existing record (check-in or leave)
            return;
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new EntityNotFoundException("User not found: " + userId));

        Attendance attendance = new Attendance();
        attendance.setUser(user);
        attendance.setDate(date);
        attendance.setStatus("HOLIDAY");
        attendanceRepository.save(attendance);
    }

    @Transactional
    public void markAbsentIfNoRecord(Long userId, LocalDate date) {
        // Only mark absent if no attendance record exists
        Optional<Attendance> existing = attendanceRepository.findByUserIdAndDate(userId, date);
        if (existing.isPresent()) {
            // Don't override existing record (check-in or leave)
            return;
        }

        // Create absent record
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new EntityNotFoundException("User not found: " + userId));

        Attendance attendance = new Attendance();
        attendance.setUser(user);
        attendance.setDate(date);
        attendance.setStatus("ABSENT");
        attendanceRepository.save(attendance);
    }

    // ── Admin: Manual attendance marking for a date range (backup for scheduled job) ──

    /**
     * Backup for the nightly markAllAbsentForYesterday job. HR can trigger this
     * manually for a date range if the scheduled job didn't run, or to backfill
     * a period.
     *
     * Rules per employee per day (weekends skipped entirely):
     *  1. Real check-in exists → never touch it.
     *  2. Holiday on this date → create/overwrite with HOLIDAY (unless a real
     *     check-in exists — handled above).
     *  3. Approved leave overlaps this date → create/overwrite with ON_LEAVE
     *     or UNPAID_LEAVE (matches the logic in createOrUpdateAttendanceForLeave).
     *  4. No holiday, no leave, no record → create ABSENT.
     *  5. No holiday, no leave, already ABSENT → no-op.
     */
    @Transactional
    public ManualAttendanceResultDto markAttendanceForDateRange(LocalDate startDate, LocalDate endDate, List<Long> userIds) {
        if (startDate == null || endDate == null) {
            throw new IllegalArgumentException("startDate and endDate are required");
        }
        if (endDate.isBefore(startDate)) {
            throw new IllegalArgumentException("endDate cannot be before startDate");
        }

        List<User> targetUsers = (userIds != null && !userIds.isEmpty())
                ? userRepository.findAllById(userIds).stream()
                .filter(u -> u.getRole() != Role.ADMIN && u.getRole() != Role.SUPERADMIN)
                .collect(Collectors.toList())
                : userRepository.findAll().stream()
                .filter(u -> u.getRole() != Role.ADMIN && u.getRole() != Role.SUPERADMIN)
                .collect(Collectors.toList());

        if (targetUsers.isEmpty()) {
            return new ManualAttendanceResultDto(0, 0, 0, 0);
        }

        List<Long> resolvedUserIds = targetUsers.stream().map(User::getId).collect(Collectors.toList());

        // Bulk-fetch once — avoids N queries per employee per day
        List<Attendance> existingRecords = attendanceRepository
                .findByUserIdInAndDateBetween(resolvedUserIds, startDate, endDate);
        Map<String, Attendance> existingByKey = existingRecords.stream()
                .collect(Collectors.toMap(a -> a.getUser().getId() + "_" + a.getDate(), a -> a));

        List<Leave> approvedLeaves = leaveRepository.findByStatusAndDateRangeOverlapAndUserIdIn(
                LeaveStatus.APPROVED, startDate, endDate, resolvedUserIds);

        int created = 0, updatedToLeave = 0, skippedHandled = 0, skippedWeekend = 0;

        for (User user : targetUsers) {
            LocalDate date = startDate;
            while (!date.isAfter(endDate)) {
                DayOfWeek dow = date.getDayOfWeek();
                if (dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY) {
                    skippedWeekend++;
                    date = date.plusDays(1);
                    continue;
                }

                Attendance existing = existingByKey.get(user.getId() + "_" + date);

                // Rule 1: real check-in always wins — never touch it
                if (existing != null && existing.getCheckIn() != null) {
                    skippedHandled++;
                    date = date.plusDays(1);
                    continue;
                }

                // Rule 2 (NEW): holiday overrides everything except a real check-in
                // (already handled above). Overwrites an existing no-check-in
                // placeholder (e.g. stale ABSENT) instead of no-op'ing on it.
                if (holidayService.isHoliday(date)) {
                    if (existing == null) {
                        Attendance a = new Attendance();
                        a.setUser(user);
                        a.setDate(date);
                        a.setStatus("HOLIDAY");
                        attendanceRepository.save(a);
                        created++;
                    } else if (!"HOLIDAY".equals(existing.getStatus())) {
                        existing.setStatus("HOLIDAY");
                        attendanceRepository.save(existing);
                        updatedToLeave++;
                    } else {
                        skippedHandled++;
                    }
                    date = date.plusDays(1);
                    continue;
                }

                LocalDate finalDate = date;
                Optional<Leave> matchingLeave = approvedLeaves.stream()
                        .filter(l -> l.getUser().getId().equals(user.getId())
                                && !finalDate.isBefore(l.getStartDate())
                                && !finalDate.isAfter(l.getEndDate()))
                        .findFirst();

                if (matchingLeave.isPresent()) {
                    String status = matchingLeave.get().getType().equalsIgnoreCase("UNPAID")
                            ? "UNPAID_LEAVE" : "ON_LEAVE";
                    if (existing == null) {
                        Attendance a = new Attendance();
                        a.setUser(user);
                        a.setDate(date);
                        a.setStatus(status);
                        attendanceRepository.save(a);
                        created++;
                    } else if (!status.equals(existing.getStatus())) {
                        existing.setStatus(status);
                        attendanceRepository.save(existing);
                        updatedToLeave++;
                    } else {
                        skippedHandled++;
                    }
                } else {
                    if (existing == null) {
                        Attendance a = new Attendance();
                        a.setUser(user);
                        a.setDate(date);
                        a.setStatus("ABSENT");
                        attendanceRepository.save(a);
                        created++;
                    } else {
                        skippedHandled++; // already ABSENT, no leave, no holiday — no-op
                    }
                }

                date = date.plusDays(1);
            }
        }

        return new ManualAttendanceResultDto(created, updatedToLeave, skippedHandled, skippedWeekend);
    }

    // ── Payroll Integration: Attendance Summary Generation ─────────────────────

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public AttendanceSummaryDto generateAttendanceSummary(Long employeeId, Long payrollPeriodId) {
        User employee = userRepository.findById(employeeId)
                .orElseThrow(() -> new EntityNotFoundException("Employee not found: " + employeeId));

        PayrollPeriod payrollPeriod = payrollPeriodRepository.findById(payrollPeriodId)
                .orElseThrow(() -> new EntityNotFoundException("Payroll period not found: " + payrollPeriodId));

        // Parse month and year to get date range
        String month = payrollPeriod.getMonth();
        Integer year = payrollPeriod.getYear() != null ? payrollPeriod.getYear() : LocalDate.now().getYear();

        Month monthEnum = parseMonth(month);
        YearMonth yearMonth = YearMonth.of(year, monthEnum);
        LocalDate startDate = yearMonth.atDay(1);
        LocalDate endDate = yearMonth.atEndOfMonth();

        // Employees who joined mid-month are only accountable from their joining date
        LocalDate joiningDate = employee.getEmployeeProfile() != null ? employee.getEmployeeProfile().getJoiningDate() : null;
        LocalDate accountableFrom = joiningDate != null && joiningDate.isAfter(startDate) ? joiningDate : startDate;

        // A past working day with no check-in, leave or holiday counts as ABSENT.
        // Only days up to yesterday are marked — today and future days are still open.
        LocalDate yesterday = LocalDate.now(AppTimeZone.PKT).minusDays(1);
        LocalDate markUntil = endDate.isBefore(yesterday) ? endDate : yesterday;
        if (!markUntil.isBefore(accountableFrom)) {
            markAttendanceForDateRange(accountableFrom, markUntil, List.of(employeeId));
        }

        // Get attendance records for the period
        List<Attendance> attendances = attendanceRepository.findByUserIdAndDateBetween(employeeId, startDate, endDate);

        // Count by status
        int presentDays = (int) attendances.stream().filter(a -> "PRESENT".equals(a.getStatus())).count();
        int lateDays = (int) attendances.stream().filter(a -> "LATE".equals(a.getStatus())).count();
        int paidLeaveDays = (int) attendances.stream().filter(a -> "ON_LEAVE".equals(a.getStatus())).count();
        int unpaidLeaveDays = (int) attendances.stream().filter(a -> "UNPAID_LEAVE".equals(a.getStatus())).count();
        int absentDays = (int) attendances.stream().filter(a -> "ABSENT".equals(a.getStatus())).count();

        // Late minutes: only the minutes after shift start + grace are charged (6:00 PM start,
        // 15 min grace, check-in 6:20 PM = 5 minutes). The latest check-in of the month, in
        // minutes after shift start, decides the punctuality bonus.
        int graceMinutes = officeHoursService.get().getGraceMinutes();
        int lateMinutes = 0;
        int latestLateMinutes = 0;
        for (Attendance a : attendances) {
            if (!"LATE".equals(a.getStatus()) || a.getCheckIn() == null) continue;
            LocalDateTime shiftStart = officeHoursService.shiftFor(a.getDate()).start();
            long afterStart = java.time.Duration.between(shiftStart, a.getCheckIn()).toMinutes();
            if (afterStart <= 0) continue;
            lateMinutes += (int) Math.max(0, afterStart - graceMinutes);
            latestLateMinutes = (int) Math.max(latestLateMinutes, afterStart);
        }

        // Calculate working days (excluding weekends and holidays). Working days
        // before the joining date are unpaid, so they are counted as absent.
        // Weekday holidays are paid and counted separately, unless the employee
        // actually worked that day (then it is already in present/late days).
        java.util.Set<LocalDate> workedDates = attendances.stream()
                .filter(a -> "PRESENT".equals(a.getStatus()) || "LATE".equals(a.getStatus()))
                .map(Attendance::getDate)
                .collect(Collectors.toSet());
        int workingDays = 0;
        int holidayDays = 0;
        LocalDate current = startDate;
        while (!current.isAfter(endDate)) {
            DayOfWeek dayOfWeek = current.getDayOfWeek();
            if (dayOfWeek != DayOfWeek.SATURDAY && dayOfWeek != DayOfWeek.SUNDAY) {
                if (holidayService.isHoliday(current)) {
                    if (!current.isBefore(accountableFrom) && !workedDates.contains(current)) {
                        holidayDays++;
                    }
                } else {
                    workingDays++;
                    if (current.isBefore(accountableFrom)) {
                        absentDays++;
                    }
                }
            }
            current = current.plusDays(1);
        }

        // Check if summary already exists
        Optional<AttendanceSummary> existing = attendanceSummaryRepository
                .findByEmployeeIdAndPayrollPeriodId(employeeId, payrollPeriodId);

        AttendanceSummary summary;
        if (existing.isPresent()) {
            summary = existing.get();
        } else {
            summary = new AttendanceSummary();
            summary.setEmployee(employee);
            summary.setPayrollPeriod(payrollPeriod);
        }

        summary.setPresentDays(presentDays);
        summary.setLateDays(lateDays);
        summary.setPaidLeaveDays(paidLeaveDays);
        summary.setUnpaidLeaveDays(unpaidLeaveDays);
        summary.setAbsentDays(absentDays);
        summary.setWorkingDays(workingDays);
        summary.setHolidayDays(holidayDays);
        summary.setLateMinutes(lateMinutes);
        summary.setLatestLateMinutes(latestLateMinutes);

        AttendanceSummary saved = attendanceSummaryRepository.save(summary);
        return mapToAttendanceSummaryDto(saved);
    }

    private Month parseMonth(String monthStr) {
        if (monthStr == null || monthStr.trim().isEmpty()) {
            return Month.JANUARY;
        }
        String clean = monthStr.trim();
        if (clean.contains(" ")) {
            clean = clean.split(" ")[0].trim();
        }
        clean = clean.toUpperCase();

        try {
            return Month.valueOf(clean);
        } catch (Exception ignored) {}

        try {
            int m = Integer.parseInt(clean);
            if (m >= 1 && m <= 12) return Month.of(m);
        } catch (Exception ignored) {}

        for (Month m : Month.values()) {
            if (m.name().startsWith(clean) || clean.startsWith(m.name().substring(0, 3))) {
                return m;
            }
        }
        return Month.JANUARY;
    }

    public void generateBulkAttendanceSummaries(Long payrollPeriodId) {
        PayrollPeriod payrollPeriod = payrollPeriodRepository.findById(payrollPeriodId)
                .orElseThrow(() -> new EntityNotFoundException("Payroll period not found: " + payrollPeriodId));

        // Get all employees (Role.EMPLOYEE only — excluding ADMIN and SUPERADMIN)
        List<User> employees = userRepository.findAll().stream()
                .filter(u -> u.getRole() != null && u.getRole() == Role.EMPLOYEE)
                .collect(Collectors.toList());

        for (User employee : employees) {
            try {
                generateAttendanceSummary(employee.getId(), payrollPeriodId);
            } catch (Exception e) {
                System.err.println("Failed to generate attendance summary for employee: " + employee.getId());
                e.printStackTrace();
            }
        }
    }

    private AttendanceSummaryDto mapToAttendanceSummaryDto(AttendanceSummary summary) {
        AttendanceSummaryDto dto = new AttendanceSummaryDto();
        dto.setId(summary.getId());
        dto.setEmployeeId(summary.getEmployee().getId());
        dto.setEmployeeName(summary.getEmployee().getName());
        dto.setPayrollPeriodId(summary.getPayrollPeriod().getId());
        dto.setPresentDays(summary.getPresentDays());
        dto.setLateDays(summary.getLateDays());
        dto.setPaidLeaveDays(summary.getPaidLeaveDays());
        dto.setUnpaidLeaveDays(summary.getUnpaidLeaveDays());
        dto.setAbsentDays(summary.getAbsentDays());
        dto.setWorkingDays(summary.getWorkingDays());
        dto.setHolidayDays(summary.getHolidayDays());
        dto.setCreatedAt(summary.getCreatedAt());
        return dto;
    }

    // ── Scheduled Job: Auto Check-Out ────────────────────────────────────────────

    // Shift is 5:00 PM – 2:00 AM PKT. Runs 15 minutes after shift end so that
    // anyone who checked in (web or biometric) and never checked out gets
    // closed out automatically — this fires on the server regardless of
    // whether anyone has the site open, unlike a browser-triggered checkout.
    // Leave/placeholder rows (checkIn == null) are excluded by the query, so
    // ON_LEAVE / UNPAID_LEAVE days are never touched.
    // Runs every 5 minutes and closes a shift's open punches AUTO_CHECKOUT_MINUTES after
    // that shift's end in Office hours (so changing Office hours moves it too). The
    // check-out time recorded is shift end + 15 min, not the moment the job ran.
    // A real scan after that still replaces the automatic time.
    static final int AUTO_CHECKOUT_MINUTES = 15;

    @Scheduled(cron = "0 */5 * * * *", zone = "Asia/Karachi")
    @Transactional
    public void autoCheckoutOpenPunches() {
        LocalDateTime now = ZonedDateTime.now(AppTimeZone.PKT).toLocalDateTime();

        List<Attendance> openPunches = attendanceRepository
                .findByCheckInIsNotNullAndCheckOutIsNullAndStatusNotIn(
                        List.of("ON_LEAVE", "UNPAID_LEAVE"));

        int closed = 0;
        for (Attendance a : openPunches) {
            LocalDateTime cutoff = officeHoursService.shiftFor(a.getDate()).end().plusMinutes(AUTO_CHECKOUT_MINUTES);
            // Someone who checked in after the shift ended still gets a short stay, not a negative one.
            if (!cutoff.isAfter(a.getCheckIn())) cutoff = a.getCheckIn().plusMinutes(AUTO_CHECKOUT_MINUTES);
            if (now.isBefore(cutoff)) continue;
            a.autoCheckOut(cutoff);
            attendanceRepository.save(a);
            closed++;
            System.out.println("Auto checkout: user " + a.getUser().getId()
                    + " closed at " + cutoff + " (checked in " + a.getCheckIn() + ", shift " + a.getDate() + ")");
        }
        if (closed > 0) {
            System.out.println("Auto checkout job: closed " + closed + " open punch(es)");
        }
    }

    // ── Scheduled Job: Mark Absences ─────────────────────────────────────────────

    // Explicit zone = "Asia/Karachi" so this fires at 2:30 AM PKT regardless of the
    // server/container's default timezone (Railway containers default to UTC, which
    // was previously causing this to fire at 2:30 AM UTC == 7:30 AM PKT).
    // Runs every 10 minutes and marks the most recent shift that ended at least
    // ABSENCE_AFTER_MINUTES ago (by Office hours). Marking only fills in people with
    // no record, so running again for the same shift changes nothing.
    static final int ABSENCE_AFTER_MINUTES = 30;

    @Scheduled(cron = "0 */10 * * * *", zone = "Asia/Karachi")
    @Transactional
    public void markAbsencesForFinishedShift() {
        markAbsences(lastFinishedShiftDate());
    }

    /** Manual trigger (HR button): same as the scheduled run. */
    @Transactional
    public void markAllAbsentForYesterday() {
        markAbsences(lastFinishedShiftDate());
    }

    /** The latest shift whose end + ABSENCE_AFTER_MINUTES has passed. */
    LocalDate lastFinishedShiftDate() {
        LocalDateTime now = ZonedDateTime.now(AppTimeZone.PKT).toLocalDateTime();
        LocalDate current = officeHoursService.shiftDateFor(now);
        boolean currentDone = !now.isBefore(officeHoursService.shiftFor(current).end().plusMinutes(ABSENCE_AFTER_MINUTES));
        return currentDone ? current : current.minusDays(1);
    }

    private void markAbsences(LocalDate shiftDate) {

        // Skip weekends entirely — no shift is expected on Saturday/Sunday,
        // so nobody should be marked ABSENT (or HOLIDAY) for those dates.
        DayOfWeek dayOfWeek = shiftDate.getDayOfWeek();
        if (dayOfWeek == DayOfWeek.SATURDAY || dayOfWeek == DayOfWeek.SUNDAY) {
            System.out.println("Skipping absence marking for " + shiftDate + " (" + dayOfWeek + ") — weekend, no shift expected.");
            return;
        }

        // Exclude ADMIN/SUPERADMIN — they are not tracked for daily attendance —
        // and deactivated accounts (people who have left).
        List<User> allUsers = userRepository.findAll().stream()
                .filter(u -> u.getRole() != Role.ADMIN && u.getRole() != Role.SUPERADMIN)
                .filter(u -> !u.isDeactivated())
                .collect(Collectors.toList());

        // FIX: check the holiday once per run, and route every employee to
        // markHolidayIfNoRecord (instead of markAbsentIfNoRecord) when the
        // shift date is a declared holiday. Previously this method ignored
        // holidayService entirely, so a "holiday" set in the HR dashboard
        // never stopped everyone from being marked ABSENT overnight.
        boolean holiday = holidayService.isHoliday(shiftDate);

        for (User user : allUsers) {
            try {
                if (holiday) {
                    markHolidayIfNoRecord(user.getId(), shiftDate);
                } else {
                    markAbsentIfNoRecord(user.getId(), shiftDate);
                }
            } catch (Exception e) {
                System.err.println("Failed to mark attendance for user " + user.getId() + " on " + shiftDate);
                e.printStackTrace();
            }
        }
    }
}