package com.hrm.system.service;

import com.hrm.system.model.OfficeHours;
import com.hrm.system.repository.OfficeHoursRepository;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Which shift a scan belongs to, and PRESENT vs LATE, for night and day shifts. */
class ShiftClockTest {

    private static OfficeHoursService clock(String start, String end, int grace) {
        OfficeHours hours = new OfficeHours();
        hours.setId(1L);
        hours.setWorkdayStart(start);
        hours.setWorkdayEnd(end);
        hours.setGraceMinutes(grace);
        OfficeHoursRepository repo = mock(OfficeHoursRepository.class);
        when(repo.findById(1L)).thenReturn(Optional.of(hours));
        return new OfficeHoursService(repo);
    }

    private static LocalDateTime at(String iso) {
        return LocalDateTime.parse(iso);
    }

    private static final LocalDate FRI = LocalDate.of(2026, 11, 27);
    private static final LocalDate THU = LocalDate.of(2026, 11, 26);
    private static final LocalDate SAT = LocalDate.of(2026, 11, 28);

    // ── Night shift 6:00 PM to 3:00 AM, 10 min grace (your office) ──────────

    @Test
    void nightShiftScansBelongToTheShiftThatStartedTheEveningBefore() {
        OfficeHoursService c = clock("18:00", "03:00", 10);
        assertEquals(FRI, c.shiftDateFor(at("2026-11-27T17:45:00")), "early arrival");
        assertEquals(FRI, c.shiftDateFor(at("2026-11-27T18:05:00")));
        assertEquals(FRI, c.shiftDateFor(at("2026-11-28T00:40:00")), "after midnight is still Friday's shift");
        assertEquals(FRI, c.shiftDateFor(at("2026-11-28T03:05:00")), "leaving after the end");
        assertEquals(FRI, c.shiftDateFor(at("2026-11-28T08:16:00")), "a morning scan is Friday's check-out, not Saturday's check-in");
        assertEquals(THU, c.shiftDateFor(at("2026-11-27T08:16:00")), "the 8:16 AM case: belongs to Thursday's shift");
        assertEquals(SAT, c.shiftDateFor(at("2026-11-28T11:00:00")), "late morning starts counting toward the next evening");
    }

    @Test
    void nightShiftPresentOrLate() {
        OfficeHoursService c = clock("18:00", "03:00", 10);
        assertEquals("PRESENT", c.calculateStatus(FRI, at("2026-11-27T17:30:00")), "early");
        assertEquals("PRESENT", c.calculateStatus(FRI, at("2026-11-27T18:10:59")), "last second of grace");
        assertEquals("LATE", c.calculateStatus(FRI, at("2026-11-27T18:11:00")));
        assertEquals("LATE", c.calculateStatus(FRI, at("2026-11-27T20:16:00")));
        assertEquals("LATE", c.calculateStatus(FRI, at("2026-11-28T01:00:00")), "after midnight is very late, not early");
    }

    @Test
    void formTimesMoveOntoTheRightDay() {
        OfficeHoursService c = clock("18:00", "03:00", 10);
        assertEquals(at("2026-11-28T02:00:00"), c.placeInShift(FRI, at("2026-11-27T02:00:00")), "2 AM check-out for Friday's shift is Saturday 2 AM");
        assertEquals(at("2026-11-27T18:30:00"), c.placeInShift(FRI, at("2026-11-27T18:30:00")));
        assertEquals(at("2026-11-28T00:30:00"), c.placeInShift(FRI, at("2026-11-27T00:30:00")));
    }

    @Test
    void shiftTimes() {
        OfficeHoursService.Shift s = clock("18:00", "03:00", 10).shiftFor(FRI);
        assertEquals(at("2026-11-27T18:00:00"), s.start());
        assertEquals(at("2026-11-28T03:00:00"), s.end());
        assertEquals(at("2026-11-27T18:11:00"), s.lateFrom());
    }

    // ── Day shift 9:00 AM to 5:00 PM keeps working the same way ───────────────

    @Test
    void dayShift() {
        OfficeHoursService c = clock("09:00", "17:00", 15);
        assertEquals(FRI, c.shiftDateFor(at("2026-11-27T08:40:00")));
        assertEquals(FRI, c.shiftDateFor(at("2026-11-27T20:00:00")), "working late");
        assertEquals(SAT, c.shiftDateFor(at("2026-11-28T08:00:00")), "next morning");
        assertEquals("PRESENT", c.calculateStatus(FRI, at("2026-11-27T09:15:30")));
        assertEquals("LATE", c.calculateStatus(FRI, at("2026-11-27T09:16:00")));
        assertEquals(at("2026-11-27T17:30:00"), c.placeInShift(FRI, at("2026-11-27T17:30:00")));
    }

    // ── The old 5:00 PM to 2:00 AM hours ──────────────────────────────────────

    @Test
    void previousHours() {
        OfficeHoursService c = clock("17:00", "02:00", 15);
        assertEquals(THU, c.shiftDateFor(at("2026-11-27T05:57:00")), "the 5:57 AM case");
        assertEquals("LATE", c.calculateStatus(FRI, at("2026-11-27T17:16:00")));
    }
}
