package com.hrm.system.service;

import org.springframework.stereotype.Service;
import com.hrm.system.config.AppTimeZone;
import com.hrm.system.dto.OfficeHoursDto;
import com.hrm.system.model.OfficeHours;
import com.hrm.system.repository.OfficeHoursRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;




@Service
public class OfficeHoursService {

    private static final Long   SETTINGS_ID           = 1L;
    private static final String DEFAULT_START         = "17:00";
    private static final String DEFAULT_END           = "02:00";
    private static final int    DEFAULT_GRACE_MINUTES = 15;
    private static final String TIMEZONE              = AppTimeZone.PKT.getId(); // "Asia/Karachi"

    private final OfficeHoursRepository officeHoursRepository;

    public OfficeHoursService(OfficeHoursRepository officeHoursRepository) {
        this.officeHoursRepository = officeHoursRepository;
    }

    @Transactional(readOnly = true)
    public OfficeHoursDto get() {
        return officeHoursRepository.findById(SETTINGS_ID)
                .map(this::mapToDto)
                .orElse(new OfficeHoursDto(DEFAULT_START, DEFAULT_END, DEFAULT_GRACE_MINUTES, TIMEZONE));
    }

    @Transactional
    public OfficeHoursDto save(OfficeHoursDto dto) {
        // Validate shift times
        LocalTime start = LocalTime.parse(dto.getWorkdayStart());
        LocalTime end = LocalTime.parse(dto.getWorkdayEnd());

        if (dto.getGraceMinutes() < 0 || dto.getGraceMinutes() > 60) {
            throw new IllegalArgumentException("Grace minutes must be between 0 and 60");
        }

        OfficeHours entity = officeHoursRepository.findById(SETTINGS_ID)
                .orElse(new OfficeHours());

        entity.setId(SETTINGS_ID);
        entity.setWorkdayStart(dto.getWorkdayStart());
        entity.setWorkdayEnd(dto.getWorkdayEnd());
        entity.setGraceMinutes(dto.getGraceMinutes());

        return mapToDto(officeHoursRepository.save(entity));
    }

    // ── Shift clock ─────────────────────────────────────────────────────────
    //
    // Every attendance record belongs to a shift, named by the date the shift STARTS.
    // With an overnight shift (e.g. 6:00 PM to 3:00 AM) a scan at 1:00 AM or 8:00 AM
    // belongs to the shift that started the evening before, not to "today".
    //
    // Each shift owns the time from halfway through the gap before it to halfway through
    // the gap after it. For 6:00 PM to 3:00 AM the gap is 3:00 AM to 6:00 PM (15 h), so
    // the shift of the 27th owns 10:30 AM on the 27th up to 10:30 AM on the 28th: an
    // 8:16 AM scan on the 28th is the 27th's check-out, never a new check-in.

    /** One shift: when it starts and ends, and the first moment a check-in counts as LATE. */
    public record Shift(LocalDate date, LocalDateTime start, LocalDateTime end, LocalDateTime lateFrom) {}

    public Shift shiftFor(LocalDate date) {
        return shiftFor(date, get());
    }

    private static Shift shiftFor(LocalDate date, OfficeHoursDto settings) {
        LocalTime startTime = LocalTime.parse(settings.getWorkdayStart());
        LocalTime endTime = LocalTime.parse(settings.getWorkdayEnd());
        LocalDateTime start = date.atTime(startTime);
        // End at or before the start means the shift runs past midnight.
        LocalDateTime end = endTime.isAfter(startTime) ? date.atTime(endTime) : date.plusDays(1).atTime(endTime);
        // The whole grace minute counts: grace 10 → 6:10:59 PM is still on time, 6:11 PM is late.
        LocalDateTime lateFrom = start.plusMinutes(settings.getGraceMinutes() + 1L);
        return new Shift(date, start, end, lateFrom);
    }

    /** Half of the off-duty gap between two shifts. */
    private static java.time.Duration halfGap(Shift shift) {
        java.time.Duration length = java.time.Duration.between(shift.start(), shift.end());
        return java.time.Duration.ofHours(24).minus(length).dividedBy(2);
    }

    /** The date of the shift a moment belongs to (see above). */
    public LocalDate shiftDateFor(LocalDateTime moment) {
        OfficeHoursDto settings = get();
        for (int offset = -1; offset <= 1; offset++) {
            Shift shift = shiftFor(moment.toLocalDate().plusDays(offset), settings);
            java.time.Duration half = halfGap(shift);
            if (!moment.isBefore(shift.start().minus(half)) && moment.isBefore(shift.end().plus(half))) {
                return shift.date();
            }
        }
        return moment.toLocalDate();
    }

    /**
     * Moves a time onto the right calendar day for a shift. Forms send the shift date with a
     * time of day, so 02:00 for the shift of the 27th arrives as "27th 02:00" but means the
     * 28th at 2 AM. Times already inside the shift's own window are kept as they are.
     */
    public LocalDateTime placeInShift(LocalDate shiftDate, LocalDateTime moment) {
        if (moment == null || shiftDate == null) return moment;
        for (int offset : new int[] {0, 1, -1}) {
            LocalDateTime candidate = moment.plusDays(offset);
            if (shiftDateFor(candidate).equals(shiftDate)) return candidate;
        }
        return moment;
    }

    /** PRESENT if the check-in is no later than shift start + grace, otherwise LATE. */
    public String calculateStatus(LocalDate shiftDate, LocalDateTime checkIn) {
        return checkIn.isBefore(shiftFor(shiftDate).lateFrom()) ? "PRESENT" : "LATE";
    }

    /**
     * Converts 24-hour string to 12-hour format.
     * "17:00" → "05:00 PM"
     * "02:00" → "02:00 AM"
     */
    public String formatTo12Hour(String time24) {
        LocalTime t = LocalTime.parse(time24);
        return t.format(DateTimeFormatter.ofPattern("hh:mm a"));
    }

    private OfficeHoursDto mapToDto(OfficeHours entity) {
        return new OfficeHoursDto(
                entity.getWorkdayStart(),
                entity.getWorkdayEnd(),
                entity.getGraceMinutes(),
                TIMEZONE
        );
    }
}
