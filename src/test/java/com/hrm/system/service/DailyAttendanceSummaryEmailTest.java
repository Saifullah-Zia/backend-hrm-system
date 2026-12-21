package com.hrm.system.service;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;

class DailyAttendanceSummaryEmailTest {

    private final DailyAttendanceSummaryService service =
            new DailyAttendanceSummaryService(null, null, null, null, null, null, null);

    private static Map<String, Object> person(String name, Object... extra) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("team", "Sales");
        for (int i = 0; i < extra.length; i += 2) m.put((String) extra[i], extra[i + 1]);
        return m;
    }

    private static Map<String, Object> summary(boolean workingDay) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("date", LocalDate.of(2026, 11, 26));
        s.put("shiftStart", "17:00");
        s.put("graceMinutes", 15);
        s.put("workingDay", workingDay);
        s.put("dayNote", workingDay ? null : "Weekend");
        s.put("present", 5);
        s.put("late", List.of(person("Late <b>Person</b>", "checkIn", "5:40 PM", "minutesLate", 40L)));
        s.put("absent", List.of(person("Absent One"), person("Absent Two")));
        s.put("forgotCheckOut", List.of(person("Forgetful", "checkIn", "5:01 PM")));
        s.put("onLeave", List.of(person("Leaver", "unpaid", true)));
        s.put("noRecord", List.of());
        return s;
    }

    @Test
    void subjectSummarisesProblems() {
        assertEquals("Attendance, Thu 26 Nov: 2 absent, 1 late, 1 forgot check-out", service.subject(summary(true)));
        assertEquals("Attendance, Thu 26 Nov (Weekend)", service.subject(summary(false)));
    }

    @Test
    void htmlListsEveryoneAndEscapesNames() {
        String html = service.html(summary(true));
        assertTrue(html.contains("Absent (2)"));
        assertTrue(html.contains("Absent One") && html.contains("Absent Two"));
        assertTrue(html.contains("Late (1)") && html.contains("checked in 5:40 PM · 40 min after shift start"));
        assertTrue(html.contains("Forgot to check out (1)") && html.contains("Forgetful"));
        assertTrue(html.contains("On leave (1)") && html.contains("unpaid"));
        assertFalse(html.contains("No attendance record"), "empty sections are left out");
        assertTrue(html.contains("Late &lt;b&gt;Person&lt;/b&gt;"), "names are HTML-escaped");
        assertFalse(html.contains("<b>Person</b>"));
        assertTrue(html.contains("5:00 PM"));
    }

    @Test
    void notificationTextIsShort() {
        assertEquals("📊 Attendance Thu 26 Nov: 5 present, 1 late, 2 absent, 1 forgot check-out.",
                service.notificationText(summary(true)));
    }
}
