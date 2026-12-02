package com.hrm.system.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hrm.system.model.Payroll;
import com.hrm.system.model.PayrollPolicy;
import com.hrm.system.repository.PayrollPolicyRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

class PayrollCalculationServiceTest {

    @Mock
    private PayrollPolicyRepository payrollPolicyRepository;

    private ObjectMapper objectMapper = new ObjectMapper();

    private PayrollCalculationService calculationService;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        calculationService = new PayrollCalculationService(payrollPolicyRepository, objectMapper);
    }

    @Test
    @DisplayName("Flat percentage tax calculation with non-round numbers (4.75% of 137,500)")
    void testFlatPercentageNonRoundNumber() {
        String jsonRule = "{\"enabled\": true, \"type\": \"PERCENTAGE\", \"percentage\": 4.75}";
        PayrollPolicy policy = new PayrollPolicy();
        policy.setIncomeTaxRule(jsonRule);
        when(payrollPolicyRepository.findByIsActiveTrue()).thenReturn(Optional.of(policy));

        BigDecimal monthlySalary = BigDecimal.valueOf(137500);
        BigDecimal expectedTax = monthlySalary.multiply(BigDecimal.valueOf(0.0475)).setScale(2, RoundingMode.HALF_UP); // 6531.25

        BigDecimal actualTax = calculationService.calculateIncomeTax(monthlySalary);
        assertEquals(expectedTax, actualTax);
        assertEquals(new BigDecimal("6531.25"), actualTax);
        assertEquals("Income Tax (Flat Rate 4.75%)", calculationService.getAppliedTaxDescription(monthlySalary));
    }

    @Test
    @DisplayName("Disabled tax policy returns ZERO tax")
    void testDisabledTaxPolicy() {
        String jsonRule = "{\"enabled\": false, \"type\": \"PERCENTAGE\", \"percentage\": 5.0}";
        PayrollPolicy policy = new PayrollPolicy();
        policy.setIncomeTaxRule(jsonRule);
        when(payrollPolicyRepository.findByIsActiveTrue()).thenReturn(Optional.of(policy));

        BigDecimal actualTax = calculationService.calculateIncomeTax(BigDecimal.valueOf(100000));
        assertEquals(BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP), actualTax);
        assertEquals("Income Tax (Exempt)", calculationService.getAppliedTaxDescription(BigDecimal.valueOf(100000)));
    }

    @Test
    @DisplayName("Progressive slabs tax mode calculation")
    void testProgressiveSlabsTaxMode() {
        String jsonRule = "{\"enabled\": true, \"type\": \"SLABS\", \"slabs\": [" +
                "{\"minAnnual\": 0, \"maxAnnual\": 600000, \"fixedTax\": 0, \"taxRate\": 0}," +
                "{\"minAnnual\": 600000, \"maxAnnual\": 1200000, \"fixedTax\": 0, \"taxRate\": 5}" +
                "]}";
        PayrollPolicy policy = new PayrollPolicy();
        policy.setIncomeTaxRule(jsonRule);
        when(payrollPolicyRepository.findByIsActiveTrue()).thenReturn(Optional.of(policy));

        // Salary = 85,000 monthly -> Annual = 1,020,000. Taxable over 600k = 420,000 @ 5% = 21,000 annual -> 1,750 monthly
        BigDecimal actualTax = calculationService.calculateIncomeTax(BigDecimal.valueOf(85000));
        assertEquals(new BigDecimal("1750.00"), actualTax);
        assertEquals("Income Tax (Progressive Slabs)", calculationService.getAppliedTaxDescription(BigDecimal.valueOf(85000)));
    }

    @Test
    @DisplayName("Legacy JSON without type field defaults to SLABS mode")
    void testLegacyJsonFallbackToSlabs() {
        String jsonRule = "{\"enabled\": true, \"slabs\": [" +
                "{\"minAnnual\": 0, \"maxAnnual\": 600000, \"fixedTax\": 0, \"taxRate\": 0}," +
                "{\"minAnnual\": 600000, \"maxAnnual\": 1200000, \"fixedTax\": 0, \"taxRate\": 5}" +
                "]}";
        PayrollPolicy policy = new PayrollPolicy();
        policy.setIncomeTaxRule(jsonRule);
        when(payrollPolicyRepository.findByIsActiveTrue()).thenReturn(Optional.of(policy));

        BigDecimal actualTax = calculationService.calculateIncomeTax(BigDecimal.valueOf(85000));
        assertEquals(new BigDecimal("1750.00"), actualTax);
    }

    private static Payroll payroll(double basic, int workingDays, int absentDays) {
        Payroll p = new Payroll();
        p.setBasicSalary(basic);
        p.setWorkingDays(workingDays);
        p.setAbsentDays(absentDays);
        p.setDailySalary(BigDecimal.valueOf(basic).divide(BigDecimal.valueOf(workingDays), 2, RoundingMode.HALF_UP).doubleValue());
        return p;
    }

    @Test
    @DisplayName("Recalculate: 18 absent days in October deducted at salary / 31 calendar days")
    void testRecalculateTotalsDeductsAbsences() {
        Payroll p = payroll(40000, 22, 18);
        p.setDailySalary(calculationService.calculateDailySalaryForMonth(BigDecimal.valueOf(40000), "October", 2026).doubleValue());

        BigDecimal tax = calculationService.recalculateTotals(p);

        assertEquals(1290.32, p.getDailySalary());
        assertEquals(0, tax.compareTo(BigDecimal.ZERO)); // 480,000/year is below the taxable threshold
        assertEquals(40000.0, p.getGrossSalary());
        assertEquals(23225.76, p.getTotalDeductions(), 0.001); // 18 x 1,290.32
        assertEquals(16774.24, p.getNetSalary(), 0.001);
    }

    @Test
    @DisplayName("Days in month: calendar length for the payroll period month formats")
    void testDaysInMonth() {
        assertEquals(31, PayrollCalculationService.daysInMonth("October", 2026));
        assertEquals(30, PayrollCalculationService.daysInMonth("November 2026", 2026));
        assertEquals(28, PayrollCalculationService.daysInMonth("FEB", 2026));
        assertEquals(29, PayrollCalculationService.daysInMonth("2", 2028));
        assertEquals(30, PayrollCalculationService.daysInMonth(null, 2026));
    }

    @Test
    @DisplayName("Recalculate: HR FBR tax override and manual deduction replace the automatic tax")
    void testRecalculateTotalsUsesFbrOverride() {
        Payroll p = payroll(100000, 22, 0);
        p.setTotalBonuses(10000.0);
        p.setFbrTaxOverride(5000.0);
        p.setManualDeduction(1000.0);

        BigDecimal tax = calculationService.recalculateTotals(p);

        assertEquals(new BigDecimal("5000.00"), tax);
        assertEquals(110000.0, p.getGrossSalary());
        assertEquals(6000.0, p.getTotalDeductions());
        assertEquals(104000.0, p.getNetSalary());
    }

    @Test
    @DisplayName("Recalculate: automatic FBR tax is based on basic salary, not on bonuses")
    void testRecalculateTotalsTaxOnBasicOnly() {
        Payroll p = payroll(85000, 22, 0);
        p.setTotalBonuses(50000.0);

        BigDecimal tax = calculationService.recalculateTotals(p);

        assertEquals(new BigDecimal("350.00"), tax); // default FBR slabs: 1% of (1,020,000 - 600,000) / 12
        assertEquals(135000.0, p.getGrossSalary());
        assertEquals(134650.0, p.getNetSalary());
    }

    @Test
    @DisplayName("Recalculate: net salary never goes below zero")
    void testRecalculateTotalsNetNotNegative() {
        Payroll p = payroll(40000, 22, 22);
        p.setManualDeduction(5000.0);

        calculationService.recalculateTotals(p);

        assertEquals(0.0, p.getNetSalary());
    }

    @Test
    @DisplayName("Tax is on the fixed basic salary: absent days do not lower it")
    void testTaxSameWithAbsences() {
        Payroll full = payroll(150000, 22, 0);
        full.setDailySalary(calculationService.calculateDailySalaryForMonth(BigDecimal.valueOf(150000), "November", 2026).doubleValue());
        Payroll absent = payroll(150000, 22, 5);
        absent.setDailySalary(full.getDailySalary());

        BigDecimal taxFull = calculationService.recalculateTotals(full);
        BigDecimal taxAbsent = calculationService.recalculateTotals(absent);

        assertEquals(taxFull, taxAbsent);
        assertEquals(calculationService.calculateIncomeTax(BigDecimal.valueOf(150000)), taxAbsent);
        assertEquals(5000.0, full.getDailySalary()); // 150,000 / 30 days of November
        assertEquals(full.getNetSalary() - 25000.0, absent.getNetSalary(), 0.001); // only 5 x 5,000 more taken off
    }

    @Test
    @DisplayName("Tax basis text names the fixed monthly and yearly basic salary, with no dashes")
    void testDescribeTaxBasis() {
        String text = calculationService.describeTaxBasis(BigDecimal.valueOf(150000));
        assertTrue(text.contains("PKR 150,000 a month"), text);
        assertTrue(text.contains("PKR 1,800,000 a year"), text);
        assertFalse(text.matches(".*[–—].*"), text);
    }
}
