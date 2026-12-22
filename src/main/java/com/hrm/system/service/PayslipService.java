package com.hrm.system.service;

import com.hrm.system.dto.PayRollDto;
import com.hrm.system.model.Payroll;
import com.hrm.system.model.PayrollItem;
import com.hrm.system.model.PayrollStatus;
import com.hrm.system.repository.PayrollItemRepository;
import com.hrm.system.repository.PayrollRepository;
import com.itextpdf.io.font.constants.StandardFonts;
import com.itextpdf.kernel.colors.ColorConstants;
import com.itextpdf.kernel.font.PdfFont;
import com.itextpdf.kernel.font.PdfFontFactory;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfWriter;
import com.itextpdf.layout.Document;
import com.itextpdf.layout.element.Cell;
import com.itextpdf.layout.element.Paragraph;
import com.itextpdf.layout.element.Table;
import com.itextpdf.layout.properties.TextAlignment;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.hrm.system.model.PayrollItemType;
import java.math.BigDecimal;
import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class PayslipService {

    private final PayrollRepository payrollRepository;
    private final PayrollItemRepository payrollItemRepository;
    private final PayrollCalculationService payrollCalculationService;

    @Autowired
    public PayslipService(PayrollRepository payrollRepository,
                          PayrollItemRepository payrollItemRepository,
                          PayrollCalculationService payrollCalculationService) {
        this.payrollRepository = payrollRepository;
        this.payrollItemRepository = payrollItemRepository;
        this.payrollCalculationService = payrollCalculationService;
    }

    /**
     * Fetches payroll data for payslip generation, enforcing ownership and status rules.
     *
     * @param requestingUserId ID of the authenticated user making the request
     * @param isPrivileged     true if requester is ADMIN or SUPERADMIN
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getPayslipData(Long payrollId, Long requestingUserId, boolean isPrivileged) {
        Payroll payroll = payrollRepository.findById(payrollId)
                .orElseThrow(() -> new RuntimeException("Payroll not found"));

        if (!isPrivileged) {
            if (requestingUserId == null || !payroll.getUser().getId().equals(requestingUserId)) {
                throw new AccessDeniedException("You are not authorized to view this payslip");
            }
            if (payroll.getStatus() != PayrollStatus.APPROVED && payroll.getStatus() != PayrollStatus.PAID) {
                throw new AccessDeniedException("This payslip is not yet available for viewing");
            }
        }

        List<PayrollItem> items = payrollItemRepository.findByPayrollId(payrollId);

        BigDecimal dailySalaryBd = payroll.getDailySalary() != null ? BigDecimal.valueOf(payroll.getDailySalary()) : BigDecimal.ZERO;
        int lateDays = payroll.getLateDays() != null ? payroll.getLateDays() : 0;
        BigDecimal grossSalaryBd = payroll.getGrossSalary() != null ? BigDecimal.valueOf(payroll.getGrossSalary()) : BigDecimal.ZERO;

        BigDecimal lateDedBd = payrollCalculationService != null
            ? payrollCalculationService.lateDeduction(payroll)
            : BigDecimal.ZERO;

        Double taxDed = null;
        if (items != null) {
            for (PayrollItem item : items) {
                if (item.getType() == PayrollItemType.DEDUCTION && item.getName() != null && item.getName().toLowerCase().contains("tax")) {
                    taxDed = item.getAmount();
                    break;
                }
            }
        }
        if (taxDed == null && payrollCalculationService != null) {
            // FBR tax is worked out on the fixed basic salary, never on gross pay
            BigDecimal basicBd = payroll.getBasicSalary() != null ? BigDecimal.valueOf(payroll.getBasicSalary()) : BigDecimal.ZERO;
            taxDed = payroll.getFbrTaxOverride() != null
                    ? payroll.getFbrTaxOverride()
                    : payrollCalculationService.calculateIncomeTax(basicBd).doubleValue();
        }

        Map<String, Object> payslipData = new HashMap<>();
        payslipData.put("employeeId", payroll.getUser().getId());
        String employeeCode = payroll.getUser().getEmployeeProfile() != null
                ? payroll.getUser().getEmployeeProfile().getEmployeeCode() : null;
        payslipData.put("employeeCode", employeeCode != null ? employeeCode : "Not added");
        payslipData.put("employeeName", payroll.getUser().getName());
        payslipData.put("employeeEmail", payroll.getUser().getEmail());
        payslipData.put("month", payroll.getPayrollPeriod().getMonth());
        payslipData.put("year", payroll.getPayrollPeriod().getYear());
        payslipData.put("basicSalary", payroll.getBasicSalary());
        payslipData.put("dailySalary", payroll.getDailySalary());
        payslipData.put("workingDays", payroll.getWorkingDays());
        payslipData.put("presentDays", payroll.getPresentDays());
        payslipData.put("lateDays", payroll.getLateDays());
        payslipData.put("paidLeaveDays", payroll.getPaidLeaveDays());
        payslipData.put("unpaidLeaveDays", payroll.getUnpaidLeaveDays());
        payslipData.put("absentDays", payroll.getAbsentDays());
        payslipData.put("totalAllowances", payroll.getTotalAllowances());
        payslipData.put("totalBonuses", payroll.getTotalBonuses());
        payslipData.put("holidayDays", payroll.getHolidayDays());
        payslipData.put("lateDeduction", lateDedBd.doubleValue());
        payslipData.put("lateMinutes", payroll.getLateMinutes());
        payslipData.put("punctualityBonus", payroll.getPunctualityBonus() != null ? payroll.getPunctualityBonus() : 0.0);
        payslipData.put("absentDeduction", payrollCalculationService == null ? 0.0 : payrollCalculationService
                .applyAbsentPolicy(payroll.getAbsentDays() != null ? payroll.getAbsentDays() : 0, dailySalaryBd).doubleValue());
        payslipData.put("unpaidLeaveDeduction", payrollCalculationService == null ? 0.0 : payrollCalculationService
                .applyUnpaidLeavePolicy(payroll.getUnpaidLeaveDays() != null ? payroll.getUnpaidLeaveDays() : 0, dailySalaryBd).doubleValue());
        payslipData.put("manualDeduction", payroll.getManualDeduction() != null ? payroll.getManualDeduction() : 0.0);
        payslipData.put("fbrTaxDeduction", taxDed != null ? taxDed : 0.0);
        payslipData.put("totalDeductions", payroll.getTotalDeductions());
        payslipData.put("grossSalary", payroll.getGrossSalary());
        payslipData.put("netSalary", payroll.getNetSalary());
        payslipData.put("status", payroll.getStatus().toString());
        payslipData.put("generatedAt", payroll.getGeneratedAt());
        payslipData.put("approvedAt", payroll.getApprovedAt());
        payslipData.put("paidAt", payroll.getPaidAt());
        payslipData.put("items", items);

        return payslipData;
    }

    /** "Late Deduction (47 min):" for per-minute payrolls, "Late Deduction:" for older ones. */
    private static String lateLabel(Map<String, Object> data) {
        return data.get("lateMinutes") instanceof Number n
                ? "Late Deduction (" + n.intValue() + " min):"
                : "Late Deduction:";
    }

    private static String esc(Object value) {
        return value == null ? "" : org.springframework.web.util.HtmlUtils.htmlEscape(value.toString());
    }

    /** A money value from the payslip data; a missing one counts as 0. */
    private static double money(Map<String, Object> data, String key) {
        return data.get(key) instanceof Number n ? n.doubleValue() : 0.0;
    }

    /** A day count from the payslip data; a missing one counts as 0. */
    private static String days(Map<String, Object> data, String key) {
        return data.get(key) instanceof Number n ? String.valueOf(n.intValue()) : "0";
    }

    private static String dayCount(Map<String, Object> data, String key) {
        String n = days(data, key);
        return n + (n.equals("1") ? " day" : " days");
    }

    private static String dateTime(Object value) {
        return value instanceof java.time.LocalDateTime t
                ? t.format(java.time.format.DateTimeFormatter.ofPattern("dd MMM yyyy, h:mm a", java.util.Locale.ENGLISH))
                : "Not yet";
    }

    private static boolean isTaxItem(PayrollItem item) {
        return item.getType() == PayrollItemType.DEDUCTION && item.getName() != null && item.getName().toLowerCase().contains("tax");
    }

    // The payroll's employee and period load lazily, so the whole payslip is built in one transaction.
    @Transactional(readOnly = true)
    public String generatePayslipHtml(Long payrollId, Long requestingUserId, boolean isPrivileged) {
        Map<String, Object> data = getPayslipData(payrollId, requestingUserId, isPrivileged);

        StringBuilder html = new StringBuilder();
        html.append("<!DOCTYPE html>\n");
        html.append("<html>\n");
        html.append("<head>\n");
        html.append("<title>Payslip - ").append(esc(data.get("month"))).append(" ").append(data.get("year")).append("</title>\n");
        html.append("<style>\n");
        html.append("body { font-family: Arial, sans-serif; margin: 20px; }\n");
        html.append(".header { text-align: center; margin-bottom: 30px; }\n");
        html.append(".section { margin-bottom: 20px; }\n");
        html.append(".label { font-weight: bold; }\n");
        html.append(".value { margin-left: 10px; }\n");
        html.append("table { width: 100%; border-collapse: collapse; margin-top: 10px; }\n");
        html.append("th, td { border: 1px solid #ddd; padding: 8px; text-align: left; }\n");
        html.append("th { background-color: #f2f2f2; }\n");
        html.append(".total { font-weight: bold; }\n");
        html.append("</style>\n");
        html.append("</head>\n");
        html.append("<body>\n");

        html.append("<div class=\"header\">\n");
        html.append("<h1>PAYSLIP</h1>\n");
        html.append("<h2>").append(esc(data.get("month"))).append(" ").append(data.get("year")).append("</h2>\n");
        html.append("</div>\n");

        html.append("<div class=\"section\">\n");
        html.append("<h3>Employee Information</h3>\n");
        html.append("<p><span class=\"label\">Employee ID:</span><span class=\"value\">").append(esc(data.get("employeeCode"))).append("</span></p>\n");
        html.append("<p><span class=\"label\">Name:</span><span class=\"value\">").append(esc(data.get("employeeName"))).append("</span></p>\n");
        html.append("<p><span class=\"label\">Email:</span><span class=\"value\">").append(esc(data.get("employeeEmail"))).append("</span></p>\n");
        html.append("</div>\n");

        html.append("<div class=\"section\">\n");
        html.append("<h3>Attendance Summary</h3>\n");
        html.append("<p><span class=\"label\">Working Days:</span><span class=\"value\">").append(data.get("workingDays")).append("</span></p>\n");
        html.append("<p><span class=\"label\">Present Days:</span><span class=\"value\">").append(data.get("presentDays")).append("</span></p>\n");
        html.append("<p><span class=\"label\">Late Days:</span><span class=\"value\">").append(data.get("lateDays")).append("</span></p>\n");
        html.append("<p><span class=\"label\">Paid Leave Days:</span><span class=\"value\">").append(data.get("paidLeaveDays")).append("</span></p>\n");
        html.append("<p><span class=\"label\">Unpaid Leave Days:</span><span class=\"value\">").append(data.get("unpaidLeaveDays")).append("</span></p>\n");
        html.append("<p><span class=\"label\">Absent Days:</span><span class=\"value\">").append(data.get("absentDays")).append("</span></p>\n");
        html.append("</div>\n");

        html.append("<div class=\"section\">\n");
        html.append("<h3>Salary Breakdown</h3>\n");
        html.append("<p><span class=\"label\">Basic Salary:</span><span class=\"value\">PKR ").append(String.format("%.2f", money(data, "basicSalary"))).append("</span></p>\n");
        html.append("<p><span class=\"label\">Daily Salary:</span><span class=\"value\">PKR ").append(String.format("%.2f", money(data, "dailySalary"))).append("</span></p>\n");
        html.append("<p><span class=\"label\">Total Allowances:</span><span class=\"value\">PKR ").append(String.format("%.2f", money(data, "totalAllowances"))).append("</span></p>\n");
        html.append("<p><span class=\"label\">Total Bonuses:</span><span class=\"value\">PKR ").append(String.format("%.2f", money(data, "totalBonuses"))).append("</span></p>\n");
        if (money(data, "punctualityBonus") > 0) html.append("<p><span class=\"label\">Punctuality Bonus:</span><span class=\"value\">PKR ").append(String.format("%.2f", money(data, "punctualityBonus"))).append("</span></p>\n");
        html.append("<p><span class=\"label\">").append(esc(lateLabel(data))).append("</span><span class=\"value\" style=\"color:#dc2626;\">- PKR ").append(String.format("%.2f", data.get("lateDeduction") != null ? data.get("lateDeduction") : 0.0)).append("</span></p>\n");
        if (money(data, "absentDeduction") > 0) html.append("<p><span class=\"label\">Absent Deduction:</span><span class=\"value\" style=\"color:#dc2626;\">- PKR ").append(String.format("%.2f", money(data, "absentDeduction"))).append("</span></p>\n");
        if (money(data, "unpaidLeaveDeduction") > 0) html.append("<p><span class=\"label\">Unpaid Leave Deduction:</span><span class=\"value\" style=\"color:#dc2626;\">- PKR ").append(String.format("%.2f", money(data, "unpaidLeaveDeduction"))).append("</span></p>\n");
        if (money(data, "manualDeduction") > 0) html.append("<p><span class=\"label\">Other Deduction:</span><span class=\"value\" style=\"color:#dc2626;\">- PKR ").append(String.format("%.2f", money(data, "manualDeduction"))).append("</span></p>\n");
        html.append("<p><span class=\"label\">FBR Tax Deduction:</span><span class=\"value\" style=\"color:#dc2626;\">- PKR ").append(String.format("%.2f", data.get("fbrTaxDeduction") != null ? data.get("fbrTaxDeduction") : 0.0)).append("</span></p>\n");
        html.append("<p><span class=\"label\">Total Deductions:</span><span class=\"value\" style=\"color:#dc2626; font-weight:bold;\">- PKR ").append(String.format("%.2f", money(data, "totalDeductions"))).append("</span></p>\n");
        
        List<PayrollItem> items = (List<PayrollItem>) data.get("items");
        if (items != null && !items.isEmpty()) {
            html.append("<div style=\"margin-top:10px; margin-bottom:10px;\">\n");
            html.append("<p><span class=\"label\">Itemized Adjustments & Tax Withholding:</span></p>\n");
            html.append("<table>\n");
            html.append("<tr><th>Item Name</th><th>Type</th><th>Amount</th><th>Description</th></tr>\n");
            for (PayrollItem item : items) {
                html.append("<tr>")
                    .append("<td>").append(esc(item.getName())).append("</td>")
                    .append("<td>").append(item.getType()).append("</td>")
                    .append("<td>PKR ").append(String.format("%.2f", item.getAmount())).append("</td>")
                    .append("<td>").append(esc(item.getDescription())).append("</td>")
                    .append("</tr>\n");
            }
            html.append("</table>\n");
            html.append("</div>\n");
        }

        html.append("<p class=\"total\"><span class=\"label\">Gross Salary:</span><span class=\"value\">PKR ").append(String.format("%.2f", money(data, "grossSalary"))).append("</span></p>\n");
        html.append("<p class=\"total\"><span class=\"label\">Net Salary:</span><span class=\"value\">PKR ").append(String.format("%.2f", money(data, "netSalary"))).append("</span></p>\n");
        html.append("</div>\n");

        html.append("<div class=\"section\">\n");
        html.append("<h3>Payment Status</h3>\n");
        html.append("<p><span class=\"label\">Status:</span><span class=\"value\">").append(data.get("status")).append("</span></p>\n");
        html.append("<p><span class=\"label\">Generated At:</span><span class=\"value\">").append(data.get("generatedAt")).append("</span></p>\n");
        html.append("<p><span class=\"label\">Approved At:</span><span class=\"value\">").append(data.get("approvedAt") != null ? data.get("approvedAt") : "N/A").append("</span></p>\n");
        html.append("<p><span class=\"label\">Paid At:</span><span class=\"value\">").append(data.get("paidAt") != null ? data.get("paidAt") : "N/A").append("</span></p>\n");
        html.append("</div>\n");

        html.append("</body>\n");
        html.append("</html>\n");

        return html.toString();
    }

    @Transactional(readOnly = true)
    public byte[] generatePayslipPdf(Long payrollId, Long requestingUserId, boolean isPrivileged) {
        Map<String, Object> data = getPayslipData(payrollId, requestingUserId, isPrivileged);

        try (ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
            PdfWriter writer = new PdfWriter(outputStream);
            PdfDocument pdf = new PdfDocument(writer);
            Document document = new Document(pdf);

            PdfFont font = PdfFontFactory.createFont(StandardFonts.HELVETICA);
            PdfFont boldFont = PdfFontFactory.createFont(StandardFonts.HELVETICA_BOLD);

            document.setFontSize(10);
            document.add(new Paragraph("JCAT Solutions")
                    .setFont(boldFont)
                    .setFontSize(16)
                    .setTextAlignment(TextAlignment.CENTER)
                    .setMarginBottom(0));
            document.add(new Paragraph("Rawalpindi, Punjab, Pakistan")
                    .setFont(font)
                    .setTextAlignment(TextAlignment.CENTER)
                    .setMarginTop(0)
                    .setMarginBottom(6));
            document.add(new Paragraph("PAYSLIP")
                    .setFont(boldFont)
                    .setFontSize(18)
                    .setTextAlignment(TextAlignment.CENTER)
                    .setMarginBottom(2));

            document.add(new Paragraph(data.get("month") + " " + data.get("year"))
                    .setFont(font)
                    .setFontSize(12)
                    .setTextAlignment(TextAlignment.CENTER)
                    .setMarginBottom(4));

            document.add(new Paragraph("Employee Information")
                    .setFont(boldFont)
                    .setFontSize(12)
                    .setMarginBottom(4));

            Table employeeTable = new Table(2);
            employeeTable.addCell(createCell("Employee ID:", boldFont));
            employeeTable.addCell(createCell(data.get("employeeCode").toString(), font));
            employeeTable.addCell(createCell("Name:", boldFont));
            employeeTable.addCell(createCell(data.get("employeeName").toString(), font));
            employeeTable.addCell(createCell("Email:", boldFont));
            employeeTable.addCell(createCell(data.get("employeeEmail").toString(), font));
            document.add(employeeTable.setMarginBottom(4));

            document.add(new Paragraph("Attendance Summary")
                    .setFont(boldFont)
                    .setFontSize(12)
                    .setMarginBottom(4));

            Table attendanceTable = new Table(3);
            attendanceTable.addCell(createCell("Working Days:", boldFont));
            attendanceTable.addCell(createCell("Present Days:", boldFont));
            attendanceTable.addCell(createCell("Late Days:", boldFont));
            attendanceTable.addCell(createCell(days(data, "workingDays"), font));
            attendanceTable.addCell(createCell(days(data, "presentDays"), font));
            attendanceTable.addCell(createCell(days(data, "lateDays"), font));
            attendanceTable.addCell(createCell("Paid Leave:", boldFont));
            attendanceTable.addCell(createCell("Unpaid Leave:", boldFont));
            attendanceTable.addCell(createCell("Absent Days:", boldFont));
            attendanceTable.addCell(createCell(days(data, "paidLeaveDays"), font));
            attendanceTable.addCell(createCell(days(data, "unpaidLeaveDays"), font));
            attendanceTable.addCell(createCell(days(data, "absentDays"), font));
            attendanceTable.addCell(createCell("Holidays (paid):", boldFont));
            attendanceTable.addCell(createCell(days(data, "holidayDays"), font));
            attendanceTable.addCell(createCell("", font));
            document.add(attendanceTable.setMarginBottom(4));

            document.add(new Paragraph("Salary Breakdown")
                    .setFont(boldFont)
                    .setFontSize(12)
                    .setMarginBottom(4));

            Table salaryTable = new Table(2);
            salaryTable.addCell(createCell("Basic Salary:", boldFont));
            salaryTable.addCell(createCell("PKR " + String.format("%.2f", money(data, "basicSalary")), font));
            salaryTable.addCell(createCell("Daily Salary:", boldFont));
            salaryTable.addCell(createCell("PKR " + String.format("%.2f", money(data, "dailySalary")), font));
            salaryTable.addCell(createCell("Total Allowances:", boldFont));
            salaryTable.addCell(createCell("PKR " + String.format("%.2f", money(data, "totalAllowances")), font));
            salaryTable.addCell(createCell("Total Bonuses:", boldFont));
            salaryTable.addCell(createCell("PKR " + String.format("%.2f", money(data, "totalBonuses")), font));

            if (money(data, "punctualityBonus") > 0) {
                salaryTable.addCell(createCell("Punctuality Bonus:", boldFont));
                salaryTable.addCell(createCell("PKR " + String.format("%.2f", money(data, "punctualityBonus")), font));
            }

            salaryTable.addCell(createCell(lateLabel(data), font));
            Cell lateCell = createCell("- PKR " + String.format("%.2f", data.get("lateDeduction") != null ? data.get("lateDeduction") : 0.0), font);
            lateCell.setFontColor(ColorConstants.RED);
            salaryTable.addCell(lateCell);

            for (String[] row : new String[][] {
                    {"Absent Deduction (" + dayCount(data, "absentDays") + "):", "absentDeduction"},
                    {"Unpaid Leave Deduction (" + dayCount(data, "unpaidLeaveDays") + "):", "unpaidLeaveDeduction"},
                    {"Other Deduction:", "manualDeduction"}}) {
                if (money(data, row[1]) <= 0) continue;
                salaryTable.addCell(createCell(row[0], font));
                Cell amount = createCell("- PKR " + String.format("%.2f", money(data, row[1])), font);
                amount.setFontColor(ColorConstants.RED);
                salaryTable.addCell(amount);
            }

            salaryTable.addCell(createCell("FBR Tax Deduction:", font));
            Cell taxCell = createCell("- PKR " + String.format("%.2f", data.get("fbrTaxDeduction") != null ? data.get("fbrTaxDeduction") : 0.0), font);
            taxCell.setFontColor(ColorConstants.RED);
            salaryTable.addCell(taxCell);

            salaryTable.addCell(createCell("Total Deductions:", boldFont));
            Cell deductionCell = createCell("- PKR " + String.format("%.2f", money(data, "totalDeductions")), boldFont);
            deductionCell.setFontColor(ColorConstants.RED);
            salaryTable.addCell(deductionCell);

            List<PayrollItem> pdfItems = (List<PayrollItem>) data.get("items");
            if (pdfItems != null && !pdfItems.isEmpty()) {
                for (PayrollItem item : pdfItems) {
                    if (isTaxItem(item)) continue; // already shown as FBR Tax Deduction
                    salaryTable.addCell(createCell("  • " + item.getName() + " (" + item.getType() + "):", font));
                    salaryTable.addCell(createCell("PKR " + String.format("%.2f", item.getAmount()), font));
                }
            }

            salaryTable.addCell(createCell("Gross Salary:", boldFont));
            salaryTable.addCell(createCell("PKR " + String.format("%.2f", money(data, "grossSalary")), boldFont));
            salaryTable.addCell(createCell("Net Salary:", boldFont));
            Cell netSalaryCell = createCell("PKR " + String.format("%.2f", money(data, "netSalary")), boldFont);
            netSalaryCell.setFontColor(ColorConstants.GREEN);
            netSalaryCell.setFontSize(14);
            salaryTable.addCell(netSalaryCell);
            document.add(salaryTable.setMarginBottom(4));

            document.add(new Paragraph("Payment Status")
                    .setFont(boldFont)
                    .setFontSize(12)
                    .setMarginBottom(4));

            Table statusTable = new Table(2);
            statusTable.addCell(createCell("Status:", boldFont));
            statusTable.addCell(createCell(data.get("status").toString(), font));
            statusTable.addCell(createCell("Generated At:", boldFont));
            statusTable.addCell(createCell(dateTime(data.get("generatedAt")), font));
            statusTable.addCell(createCell("Approved At:", boldFont));
            statusTable.addCell(createCell(dateTime(data.get("approvedAt")), font));
            statusTable.addCell(createCell("Paid At:", boldFont));
            statusTable.addCell(createCell(dateTime(data.get("paidAt")), font));
            document.add(statusTable);

            document.close();

            return outputStream.toByteArray();
        } catch (Exception e) {
            throw new RuntimeException("Failed to generate PDF", e);
        }
    }

    private Cell createCell(String text, PdfFont font) {
        return new Cell()
                .add(new Paragraph(text).setFont(font))
                .setPadding(2);
    }
}