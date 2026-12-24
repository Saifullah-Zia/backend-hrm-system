package com.hrm.system.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hrm.system.model.Payroll;
import com.hrm.system.model.PayrollPolicy;
import com.hrm.system.repository.PayrollPolicyRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;

@Service
public class PayrollCalculationService {

    private final PayrollPolicyRepository payrollPolicyRepository;
    private final ObjectMapper objectMapper;

    @Autowired
    public PayrollCalculationService(PayrollPolicyRepository payrollPolicyRepository, ObjectMapper objectMapper) {
        this.payrollPolicyRepository = payrollPolicyRepository;
        this.objectMapper = objectMapper;
    }

    public BigDecimal calculateDailySalary(BigDecimal basicSalary, int workingDays) {
        if (workingDays <= 0) {
            throw new IllegalArgumentException("Working days must be greater than 0");
        }
        if (basicSalary == null || basicSalary.compareTo(BigDecimal.ZERO) <= 0) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        return basicSalary.divide(BigDecimal.valueOf(workingDays), 2, RoundingMode.HALF_UP);
    }

    /**
     * Company rule: the daily rate is the monthly salary divided by the calendar
     * days of the payroll month (31 for October, 28/29 for February), so weekends
     * and holidays are paid and only absent / unpaid-leave days are deducted.
     */
    public BigDecimal calculateDailySalaryForMonth(BigDecimal basicSalary, String month, Integer year) {
        return calculateDailySalary(basicSalary, daysInMonth(month, year));
    }

    /** Calendar days of a payroll period month such as "October", "October 2026", "OCT" or "10". */
    public static int daysInMonth(String month, Integer year) {
        if (month == null || month.trim().isEmpty() || year == null) return 30;
        String clean = month.trim().split("\\s+")[0].toUpperCase();
        java.time.Month m = null;
        try {
            m = java.time.Month.valueOf(clean);
        } catch (IllegalArgumentException ignored) {
            for (java.time.Month candidate : java.time.Month.values()) {
                if (clean.length() >= 3 && candidate.name().startsWith(clean)) { m = candidate; break; }
            }
            if (m == null) {
                try { m = java.time.Month.of(Integer.parseInt(clean)); } catch (Exception e) { return 30; }
            }
        }
        return java.time.YearMonth.of(year, m).lengthOfMonth();
    }

    public BigDecimal calculateGrossSalary(BigDecimal basicSalary, BigDecimal totalAllowances, BigDecimal totalBonuses) {
        BigDecimal basic = basicSalary != null && basicSalary.compareTo(BigDecimal.ZERO) > 0 ? basicSalary : BigDecimal.ZERO;
        BigDecimal allowances = totalAllowances != null && totalAllowances.compareTo(BigDecimal.ZERO) > 0 ? totalAllowances : BigDecimal.ZERO;
        BigDecimal bonuses = totalBonuses != null && totalBonuses.compareTo(BigDecimal.ZERO) > 0 ? totalBonuses : BigDecimal.ZERO;
        return basic.add(allowances).add(bonuses).setScale(2, RoundingMode.HALF_UP);
    }

    public BigDecimal calculateDeductions(int unpaidLeaveDays, int absentDays, int lateDays,
                                       BigDecimal dailySalary, BigDecimal manualDeductions) {
        return calculateDeductions(unpaidLeaveDays, absentDays, lateDays, dailySalary, manualDeductions, BigDecimal.ZERO);
    }

    public BigDecimal calculateDeductions(int unpaidLeaveDays, int absentDays, int lateDays,
                                       BigDecimal dailySalary, BigDecimal manualDeductions, BigDecimal incomeTax) {
        BigDecimal daily = dailySalary != null ? dailySalary : BigDecimal.ZERO;
        BigDecimal manual = manualDeductions != null && manualDeductions.compareTo(BigDecimal.ZERO) > 0 ? manualDeductions : BigDecimal.ZERO;
        BigDecimal tax = incomeTax != null && incomeTax.compareTo(BigDecimal.ZERO) > 0 ? incomeTax : BigDecimal.ZERO;

        BigDecimal unpaidLeaveDeduction = applyUnpaidLeavePolicy(unpaidLeaveDays, daily);
        BigDecimal absentDeduction = applyAbsentPolicy(absentDays, daily);
        BigDecimal lateDeduction = applyLatePolicy(lateDays, daily);

        return unpaidLeaveDeduction.add(absentDeduction).add(lateDeduction).add(manual).add(tax).setScale(2, RoundingMode.HALF_UP);
    }

    public BigDecimal calculateNetSalary(BigDecimal grossSalary, BigDecimal totalDeductions) {
        BigDecimal gross = grossSalary != null ? grossSalary : BigDecimal.ZERO;
        BigDecimal deductions = totalDeductions != null ? totalDeductions : BigDecimal.ZERO;
        return gross.subtract(deductions).setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * Recompute gross, total deductions and net salary from the payroll's stored
     * inputs (basic, allowances, bonuses, attendance days, manual deduction).
     * FBR tax is worked out on the basic salary unless HR has set an override.
     *
     * @return the income tax applied, so the caller can keep the tax line item in sync
     */
    public BigDecimal recalculateTotals(Payroll payroll) {
        BigDecimal basic = toBd(payroll.getBasicSalary());
        applyPunctualityBonus(payroll);
        BigDecimal gross = calculateGrossSalary(basic, toBd(payroll.getTotalAllowances()),
                toBd(payroll.getTotalBonuses()).add(toBd(payroll.getPunctualityBonus())));

        BigDecimal incomeTax = payroll.getFbrTaxOverride() != null
                ? toBd(payroll.getFbrTaxOverride()).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP)
                : calculateIncomeTax(basic);

        BigDecimal daily = toBd(payroll.getDailySalary());
        BigDecimal manual = toBd(payroll.getManualDeduction()).max(BigDecimal.ZERO);
        BigDecimal deductions = applyUnpaidLeavePolicy(payroll.getUnpaidLeaveDays() != null ? payroll.getUnpaidLeaveDays() : 0, daily)
                .add(applyAbsentPolicy(payroll.getAbsentDays() != null ? payroll.getAbsentDays() : 0, daily))
                .add(lateDeduction(payroll))
                .add(manual)
                .add(incomeTax.max(BigDecimal.ZERO))
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal net = calculateNetSalary(gross, deductions).max(BigDecimal.ZERO);

        payroll.setGrossSalary(gross.doubleValue());
        payroll.setTotalDeductions(deductions.doubleValue());
        payroll.setNetSalary(net.doubleValue());
        return incomeTax;
    }

    // ── Late minutes and punctuality bonus ──────────────────────────────────

    /** Used when no payroll policy sets a limit: a check-in after 6:30 PM for a 6:00 PM start. */
    public static final int DEFAULT_BONUS_LATE_LIMIT_MINUTES = 30;

    /** Daily rate / minutes in one shift (2,000 a day, 9-hour shift = 3.70 a minute). */
    public BigDecimal lateMinuteRate(Payroll payroll) {
        int shift = payroll.getShiftMinutes() != null && payroll.getShiftMinutes() > 0 ? payroll.getShiftMinutes() : 0;
        if (shift == 0) return BigDecimal.ZERO;
        return toBd(payroll.getDailySalary()).divide(BigDecimal.valueOf(shift), 6, RoundingMode.HALF_UP);
    }

    /**
     * Late deduction of a payroll. New payrolls: late minutes after the grace period times the
     * per-minute rate. Payrolls made before (no late minutes saved): the old per-late rule.
     */
    public BigDecimal lateDeduction(Payroll payroll) {
        if (payroll.getLateMinutes() == null) {
            return applyLatePolicy(payroll.getLateDays() != null ? payroll.getLateDays() : 0, toBd(payroll.getDailySalary()));
        }
        return lateMinuteRate(payroll).multiply(BigDecimal.valueOf(Math.max(0, payroll.getLateMinutes())))
                .setScale(2, RoundingMode.HALF_UP);
    }

    /** The punctuality bonus settings of the active policy: amount (0 = off) and late limit. */
    public BigDecimal punctualityBonusAmount() {
        return payrollPolicyRepository.findByIsActiveTrue()
                .map(p -> p.getPunctualityBonusAmount())
                .filter(a -> a != null && a > 0)
                .map(a -> BigDecimal.valueOf(a).setScale(2, RoundingMode.HALF_UP))
                .orElse(BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP));
    }

    /** Used when the policy does not say: one late after the grace period is allowed each month. */
    public static final int DEFAULT_BONUS_ALLOWED_LATES = 1;

    public int bonusAllowedLates() {
        return payrollPolicyRepository.findByIsActiveTrue()
                .map(p -> p.getBonusAllowedLates())
                .filter(n -> n != null && n >= 0)
                .orElse(DEFAULT_BONUS_ALLOWED_LATES);
    }

    public int bonusLateLimitMinutes() {
        return payrollPolicyRepository.findByIsActiveTrue()
                .map(p -> p.getBonusLateLimitMinutes())
                .filter(m -> m != null && m >= 0)
                .orElse(DEFAULT_BONUS_LATE_LIMIT_MINUTES);
    }

    /**
     * Punctuality bonus: paid when the month has no absent day, no leave of any kind, no more lates
     * after the grace period than the policy allows, and no check-in later than the limit after shift
     * start (that one ends it even as the first late). Payrolls under the old rule get none.
     */
    public void applyPunctualityBonus(Payroll payroll) {
        if (payroll.getLateMinutes() == null) {
            payroll.setPunctualityBonus(null);
            payroll.setPunctualityNote(null);
            return;
        }
        BigDecimal amount = punctualityBonusAmount();
        if (amount.signum() == 0) {
            payroll.setPunctualityBonus(0.0);
            payroll.setPunctualityNote("Punctuality bonus is not set in the payroll policy");
            return;
        }
        int limit = bonusLateLimitMinutes();
        java.util.List<String> reasons = new java.util.ArrayList<>();
        int absent = payroll.getAbsentDays() != null ? payroll.getAbsentDays() : 0;
        int leave = (payroll.getPaidLeaveDays() != null ? payroll.getPaidLeaveDays() : 0)
                + (payroll.getUnpaidLeaveDays() != null ? payroll.getUnpaidLeaveDays() : 0);
        int latest = payroll.getLatestLateMinutes() != null ? payroll.getLatestLateMinutes() : 0;
        int lates = payroll.getLateDays() != null ? payroll.getLateDays() : 0;
        int allowed = bonusAllowedLates();
        if (absent > 0) reasons.add(absent + (absent == 1 ? " absent day" : " absent days"));
        if (leave > 0) reasons.add(leave + (leave == 1 ? " leave day" : " leave days"));
        if (lates > allowed) reasons.add(lates + " late days after grace (" + allowed + " allowed)");
        if (latest > limit) reasons.add("came " + latest + " min after shift start (limit " + limit + " min)");
        if (reasons.isEmpty()) {
            payroll.setPunctualityBonus(amount.doubleValue());
            payroll.setPunctualityNote("Eligible: no absence, no leave, " + lates + " of " + allowed + " allowed late" + (allowed == 1 ? "" : "s") + " used, never later than " + limit + " min");
        } else {
            payroll.setPunctualityBonus(0.0);
            payroll.setPunctualityNote("Not eligible: " + String.join(", ", reasons));
        }
    }

    private static BigDecimal toBd(Double value) {
        return value != null ? BigDecimal.valueOf(value) : BigDecimal.ZERO;
    }

    public BigDecimal calculateIncomeTax(BigDecimal monthlyTaxableSalary) {
        if (monthlyTaxableSalary == null || monthlyTaxableSalary.compareTo(BigDecimal.ZERO) <= 0) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }

        Optional<PayrollPolicy> policyOpt = payrollPolicyRepository.findByIsActiveTrue();
        if (policyOpt.isPresent() && policyOpt.get().getIncomeTaxRule() != null && !policyOpt.get().getIncomeTaxRule().trim().isEmpty()) {
            try {
                JsonNode rule = objectMapper.readTree(policyOpt.get().getIncomeTaxRule());
                if (rule.has("enabled") && !rule.get("enabled").asBoolean()) {
                    return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
                }

                // Flat Percentage Mode
                boolean isPercentageType = rule.has("type") && "PERCENTAGE".equalsIgnoreCase(rule.get("type").asText());
                if (isPercentageType || (rule.has("percentage") && !rule.has("type"))) {
                    double pct = rule.has("percentage") ? rule.get("percentage").asDouble() : 0.0;
                    if (pct <= 0) {
                        return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
                    }
                    BigDecimal rate = BigDecimal.valueOf(pct).divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP);
                    return monthlyTaxableSalary.multiply(rate).setScale(2, RoundingMode.HALF_UP);
                }

                // Progressive Slabs Mode
                if (rule.has("slabs") && rule.get("slabs").isArray()) {
                    BigDecimal annualTaxableIncome = monthlyTaxableSalary.multiply(BigDecimal.valueOf(12));
                    BigDecimal calculatedAnnualTax = BigDecimal.ZERO;
                    boolean slabMatched = false;

                    for (JsonNode slab : rule.get("slabs")) {
                        BigDecimal minAnnual = slab.has("minAnnual") ? BigDecimal.valueOf(slab.get("minAnnual").asDouble()) : BigDecimal.ZERO;
                        BigDecimal maxAnnual = slab.has("maxAnnual") ? BigDecimal.valueOf(slab.get("maxAnnual").asDouble()) : BigDecimal.valueOf(Double.MAX_VALUE);
                        BigDecimal fixedTax = slab.has("fixedTax") ? BigDecimal.valueOf(slab.get("fixedTax").asDouble()) : BigDecimal.ZERO;
                        double taxRate = slab.has("taxRate") ? slab.get("taxRate").asDouble() : 0.0;

                        if (annualTaxableIncome.compareTo(minAnnual) > 0 && annualTaxableIncome.compareTo(maxAnnual) <= 0) {
                            BigDecimal excess = annualTaxableIncome.subtract(minAnnual);
                            BigDecimal variableTax = excess.multiply(BigDecimal.valueOf(taxRate).divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP));
                            calculatedAnnualTax = fixedTax.add(variableTax);
                            slabMatched = true;
                            break;
                        }
                    }

                    if (slabMatched) {
                        return calculatedAnnualTax.divide(BigDecimal.valueOf(12), 2, RoundingMode.HALF_UP);
                    }
                }
            } catch (Exception e) {
                // Fallback to standard FBR Pakistan slab calculation
            }
        }

        // Standard Pakistan FBR Salaried Slabs (Finance Act 2026 Fallback)
        BigDecimal annualTaxableIncome = monthlyTaxableSalary.multiply(BigDecimal.valueOf(12));
        BigDecimal annualTax = BigDecimal.ZERO;
        double annualVal = annualTaxableIncome.doubleValue();

        if (annualVal <= 600000) {
            annualTax = BigDecimal.ZERO;
        } else if (annualVal <= 1200000) {
            // 1% of amount above Rs. 600,000
            annualTax = annualTaxableIncome.subtract(BigDecimal.valueOf(600000))
                    .multiply(BigDecimal.valueOf(0.01));
        } else if (annualVal <= 2200000) {
            // Rs. 6,000 + 11% of amount above Rs. 1,200,000
            annualTax = BigDecimal.valueOf(6000)
                    .add(annualTaxableIncome.subtract(BigDecimal.valueOf(1200000)).multiply(BigDecimal.valueOf(0.11)));
        } else if (annualVal <= 3200000) {
            // Rs. 116,000 + 20% of amount above Rs. 2,200,000
            annualTax = BigDecimal.valueOf(116000)
                    .add(annualTaxableIncome.subtract(BigDecimal.valueOf(2200000)).multiply(BigDecimal.valueOf(0.20)));
        } else if (annualVal <= 4100000) {
            // Rs. 316,000 + 25% of amount above Rs. 3,200,000
            annualTax = BigDecimal.valueOf(316000)
                    .add(annualTaxableIncome.subtract(BigDecimal.valueOf(3200000)).multiply(BigDecimal.valueOf(0.25)));
        } else {
            // Rs. 541,000 + 29% of amount above Rs. 4,100,000
            annualTax = BigDecimal.valueOf(541000)
                    .add(annualTaxableIncome.subtract(BigDecimal.valueOf(4100000)).multiply(BigDecimal.valueOf(0.29)));
        }

        return annualTax.divide(BigDecimal.valueOf(12), 2, RoundingMode.HALF_UP);
    }

    /** In words: the fixed monthly basic salary the tax is worked out on, and its yearly amount. */
    public String describeTaxBasis(BigDecimal monthlyBasicSalary) {
        BigDecimal monthly = monthlyBasicSalary == null ? BigDecimal.ZERO : monthlyBasicSalary.max(BigDecimal.ZERO);
        BigDecimal yearly = monthly.multiply(BigDecimal.valueOf(12));
        return String.format("Worked out on the fixed basic salary of PKR %,.0f a month (PKR %,.0f a year). Absent days do not change it.",
                monthly.doubleValue(), yearly.doubleValue());
    }

    public String getAppliedTaxDescription(BigDecimal monthlyTaxableSalary) {
        if (monthlyTaxableSalary == null || monthlyTaxableSalary.compareTo(BigDecimal.ZERO) <= 0) {
            return "Monthly withholding tax";
        }

        Optional<PayrollPolicy> policyOpt = payrollPolicyRepository.findByIsActiveTrue();
        if (policyOpt.isPresent() && policyOpt.get().getIncomeTaxRule() != null && !policyOpt.get().getIncomeTaxRule().trim().isEmpty()) {
            try {
                JsonNode rule = objectMapper.readTree(policyOpt.get().getIncomeTaxRule());
                if (rule.has("enabled") && !rule.get("enabled").asBoolean()) {
                    return "Income Tax (Exempt)";
                }
                boolean isPercentageType = rule.has("type") && "PERCENTAGE".equalsIgnoreCase(rule.get("type").asText());
                if (isPercentageType || (rule.has("percentage") && !rule.has("type"))) {
                    double pct = rule.has("percentage") ? rule.get("percentage").asDouble() : 0.0;
                    return String.format("Income Tax (Flat Rate %.2f%%)", pct);
                }
                return "Income Tax (Progressive Slabs)";
            } catch (Exception ignored) {}
        }
        return "Income Tax (Progressive Slabs)";
    }

    public BigDecimal applyLatePolicy(int lateCount, BigDecimal dailySalary) {
        BigDecimal daily = dailySalary != null ? dailySalary : BigDecimal.ZERO;
        Optional<PayrollPolicy> policyOpt = payrollPolicyRepository.findByIsActiveTrue();
        if (policyOpt.isEmpty()) {
            if (lateCount <= 3) return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
            return BigDecimal.valueOf((lateCount - 3) * 100.0).setScale(2, RoundingMode.HALF_UP);
        }

        try {
            PayrollPolicy policy = policyOpt.get();
            if (policy.getLateDeductionRule() != null && !policy.getLateDeductionRule().isEmpty()) {
                JsonNode rule = objectMapper.readTree(policy.getLateDeductionRule());
                int freeLates = rule.has("freeLates") ? rule.get("freeLates").asInt() : 3;
                double deductionPerLate = rule.has("deductionPerLate") ? rule.get("deductionPerLate").asDouble() : 100.0;
                
                if (lateCount <= freeLates) return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
                return BigDecimal.valueOf((lateCount - freeLates) * deductionPerLate).setScale(2, RoundingMode.HALF_UP);
            }
        } catch (Exception ignored) {}

        if (lateCount <= 3) return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        return BigDecimal.valueOf((lateCount - 3) * 100.0).setScale(2, RoundingMode.HALF_UP);
    }

    public BigDecimal applyUnpaidLeavePolicy(int unpaidLeaveDays, BigDecimal dailySalary) {
        BigDecimal daily = dailySalary != null ? dailySalary : BigDecimal.ZERO;
        Optional<PayrollPolicy> policyOpt = payrollPolicyRepository.findByIsActiveTrue();
        if (policyOpt.isEmpty()) {
            return daily.multiply(BigDecimal.valueOf(unpaidLeaveDays)).setScale(2, RoundingMode.HALF_UP);
        }

        try {
            PayrollPolicy policy = policyOpt.get();
            if (policy.getUnpaidLeaveDeductionRule() != null && !policy.getUnpaidLeaveDeductionRule().isEmpty()) {
                JsonNode rule = objectMapper.readTree(policy.getUnpaidLeaveDeductionRule());
                double deductionPercentage = rule.has("deductionPercentage") 
                    ? rule.get("deductionPercentage").asDouble() : 100.0;
                
                BigDecimal rate = BigDecimal.valueOf(deductionPercentage).divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP);
                return daily.multiply(BigDecimal.valueOf(unpaidLeaveDays)).multiply(rate).setScale(2, RoundingMode.HALF_UP);
            }
        } catch (Exception ignored) {}

        return daily.multiply(BigDecimal.valueOf(unpaidLeaveDays)).setScale(2, RoundingMode.HALF_UP);
    }

    public BigDecimal applyAbsentPolicy(int absentDays, BigDecimal dailySalary) {
        BigDecimal daily = dailySalary != null ? dailySalary : BigDecimal.ZERO;
        Optional<PayrollPolicy> policyOpt = payrollPolicyRepository.findByIsActiveTrue();
        if (policyOpt.isEmpty()) {
            return daily.multiply(BigDecimal.valueOf(absentDays)).setScale(2, RoundingMode.HALF_UP);
        }

        try {
            PayrollPolicy policy = policyOpt.get();
            if (policy.getAbsentDeductionRule() != null && !policy.getAbsentDeductionRule().isEmpty()) {
                JsonNode rule = objectMapper.readTree(policy.getAbsentDeductionRule());
                double deductionPercentage = rule.has("deductionPercentage") 
                    ? rule.get("deductionPercentage").asDouble() : 100.0;
                
                BigDecimal rate = BigDecimal.valueOf(deductionPercentage).divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP);
                return daily.multiply(BigDecimal.valueOf(absentDays)).multiply(rate).setScale(2, RoundingMode.HALF_UP);
            }
        } catch (Exception ignored) {}

        return daily.multiply(BigDecimal.valueOf(absentDays)).setScale(2, RoundingMode.HALF_UP);
    }
}
