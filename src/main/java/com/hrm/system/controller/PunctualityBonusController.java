package com.hrm.system.controller;

import com.hrm.system.security.AccessGuard;
import com.hrm.system.service.PayrollCalculationService;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/** What the signed-in employee needs to know about the punctuality bonus (e.g. on the leave form). */
@RestController
public class PunctualityBonusController {

    private final PayrollCalculationService payrollCalculationService;
    private final AccessGuard accessGuard;
    private final JdbcTemplate jdbc;

    public PunctualityBonusController(PayrollCalculationService payrollCalculationService,
                                      AccessGuard accessGuard, JdbcTemplate jdbc) {
        this.payrollCalculationService = payrollCalculationService;
        this.accessGuard = accessGuard;
        this.jdbc = jdbc;
    }

    /** Bonus amount (0 = off), the late limit, and the months this person has already lost it, with the reason. */
    @GetMapping("/api/punctuality-bonus/me")
    public ResponseEntity<Map<String, Object>> mine() {
        Long userId = accessGuard.currentUserId();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("amount", payrollCalculationService.punctualityBonusAmount());
        out.put("lateLimitMinutes", payrollCalculationService.bonusLateLimitMinutes());
        Map<String, String> lost = new LinkedHashMap<>();
        if (userId != null) {
            try {
                jdbc.query("SELECT month, reason FROM punctuality_bonus_alert WHERE user_id = ? ORDER BY month DESC LIMIT 3",
                        rs -> { lost.put(rs.getString("month"), rs.getString("reason")); }, userId);
            } catch (Exception ignored) {
                // table not there yet: nothing lost
            }
        }
        out.put("lostMonths", lost);
        return ResponseEntity.ok(out);
    }
}
