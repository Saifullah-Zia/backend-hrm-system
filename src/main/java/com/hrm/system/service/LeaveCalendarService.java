package com.hrm.system.service;

import com.hrm.system.model.EmployeeProfile;
import com.hrm.system.model.Leave;
import com.hrm.system.model.LeaveStatus;
import com.hrm.system.model.User;
import com.hrm.system.repository.HolidayRepository;
import com.hrm.system.repository.LeaveRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.MonthDay;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Who is on leave between two dates, with team (department) for grouping, plus holidays. */
@Service
public class LeaveCalendarService {

    /** Longest range one request may ask for (a month view needs up to 6 weeks). */
    static final int MAX_DAYS = 62;

    private final LeaveRepository leaveRepository;
    private final HolidayRepository holidayRepository;

    public LeaveCalendarService(LeaveRepository leaveRepository, HolidayRepository holidayRepository) {
        this.leaveRepository = leaveRepository;
        this.holidayRepository = holidayRepository;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> calendar(LocalDate from, LocalDate to, boolean includePending) {
        if (from == null || to == null || to.isBefore(from)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a valid date range");
        }
        if (ChronoUnit.DAYS.between(from, to) > MAX_DAYS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The range can be at most " + MAX_DAYS + " days");
        }

        List<LeaveStatus> statuses = includePending
                ? List.of(LeaveStatus.APPROVED, LeaveStatus.PENDING)
                : List.of(LeaveStatus.APPROVED);

        List<Map<String, Object>> leaves = new ArrayList<>();
        for (Leave leave : leaveRepository.findCalendar(statuses, from, to)) {
            User user = leave.getUser();
            if (user == null) continue;
            EmployeeProfile profile = user.getEmployeeProfile();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", leave.getId());
            row.put("userId", user.getId());
            row.put("employeeName", displayName(user, profile));
            row.put("departmentId", profile != null && profile.getDepartment() != null ? profile.getDepartment().getId() : null);
            row.put("departmentName", profile != null && profile.getDepartment() != null ? profile.getDepartment().getName() : null);
            row.put("type", leave.getType());
            row.put("status", leave.getStatus().name());
            row.put("startDate", leave.getStartDate());
            row.put("endDate", leave.getEndDate());
            row.put("durationDays", leave.getDurationDays());
            leaves.add(row);
        }
        leaves.sort(Comparator.comparing((Map<String, Object> r) -> String.valueOf(r.get("employeeName")).toLowerCase())
                .thenComparing(r -> (LocalDate) r.get("startDate")));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("from", from);
        body.put("to", to);
        body.put("leaves", leaves);
        body.put("holidays", holidays(from, to));
        return body;
    }

    private List<Map<String, Object>> holidays(LocalDate from, LocalDate to) {
        List<Map<String, Object>> result = new ArrayList<>();
        holidayRepository.findByIsActiveTrueOrderByDateAsc().forEach(h -> {
            if (h.getDate() == null) return;
            List<LocalDate> dates = new ArrayList<>();
            if (Boolean.TRUE.equals(h.getIsRecurring())) {
                MonthDay md = MonthDay.from(h.getDate());
                for (int year = from.getYear(); year <= to.getYear(); year++) {
                    if (md.isValidYear(year)) dates.add(md.atYear(year));
                }
            } else {
                dates.add(h.getDate());
            }
            for (LocalDate d : dates) {
                if (!d.isBefore(from) && !d.isAfter(to)) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("date", d);
                    row.put("name", h.getName());
                    result.add(row);
                }
            }
        });
        result.sort(Comparator.comparing(r -> (LocalDate) r.get("date")));
        return result;
    }

    private static String displayName(User user, EmployeeProfile profile) {
        if (profile != null) {
            String name = ((profile.getFirstName() == null ? "" : profile.getFirstName()) + " "
                    + (profile.getLastName() == null ? "" : profile.getLastName())).trim();
            if (!name.isEmpty()) return name;
        }
        return user.getName();
    }
}
