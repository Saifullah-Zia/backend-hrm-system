package com.hrm.system.service;

import com.hrm.system.dto.ResignationDto;
import com.hrm.system.enumm.OffboardingTaskCategory;
import com.hrm.system.enumm.OffboardingTaskStatus;
import com.hrm.system.enumm.ResignationStatus;
import com.hrm.system.exception.BadRequestException;
import com.hrm.system.exception.ResourceNotFoundException;
import com.hrm.system.model.*;
import com.hrm.system.repository.EmployeeProfileRepository;
import com.hrm.system.repository.OffboardingTaskRepository;
import com.hrm.system.repository.ResignationRepository;
import com.hrm.system.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ResignationService {

    private final ResignationRepository resignationRepository;
    private final EmployeeProfileRepository employeeProfileRepository;
    private final UserRepository userRepository;
    private final OffboardingTaskRepository offboardingTaskRepository;
    private final NotificationService notificationService;
    private final EmailService emailService;

    private static final String NOTIF_TYPE = "RESIGNATION";


    // SUBMIT a resignation

    @Transactional
    public ResignationDto.Response submitResignation(ResignationDto.Request request) {
        if (request.getEmployeeId() == null || request.getResignationDate() == null || request.getLastWorkingDay() == null) {
            throw new BadRequestException("Resignation date and last working day are required.");
        }
        if (request.getReason() == null || request.getReason().isBlank()) {
            throw new BadRequestException("Please write your reason for leaving.");
        }
        if (request.getReason().length() > MAX_LETTER_LENGTH) {
            throw new BadRequestException("The letter is too long. Please keep it under " + MAX_LETTER_LENGTH + " characters.");
        }
        if (request.getLastWorkingDay().isBefore(request.getResignationDate())) {
            throw new BadRequestException("The last working day cannot be before the resignation date.");
        }

        boolean alreadyExists = resignationRepository.existsByEmployeeProfile_IdAndStatusIn(
                request.getEmployeeId(),
                List.of(ResignationStatus.PENDING, ResignationStatus.APPROVED));

        if (alreadyExists) {
            throw new BadRequestException("Employee already has an active resignation request");
        }

        EmployeeProfile employee = employeeProfileRepository
                .findByIdWithUser(request.getEmployeeId())
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Employee not found: " + request.getEmployeeId()));

        Resignation resignation = Resignation.builder()
                .employeeProfile(employee)
                .resignationDate(request.getResignationDate())
                .lastWorkingDay(request.getLastWorkingDay())
                .reason(request.getReason().trim())
                .resignationType(request.getResignationType())
                // Company policy: one month's notice. HR can change this date when approving.
                .noticePeriodEndDate(request.getResignationDate().plusMonths(NOTICE_MONTHS))
                .status(ResignationStatus.PENDING)
                .build();

        Resignation saved = resignationRepository.save(resignation);

        String employeeName   = employee.getFirstName() + " " + employee.getLastName();
        Long   employeeUserId = getUserId(employee);

        if (employeeUserId != null) {
            notificationService.createNotification(
                    employeeUserId,
                    "Your resignation has been submitted and is pending HR review. Last working day: "
                            + saved.getLastWorkingDay() + ".",
                    NOTIF_TYPE,
                    employeeUserId,
                    saved.getId()
            );
        }

        notifyAllHr(
                "New resignation submitted by " + employeeName
                        + ". Last working day: " + saved.getLastWorkingDay() + ".",
                employeeUserId,
                saved.getId()
        );
        emailHrAboutNewResignation(saved, employee, employeeName, employeeUserId);

        return mapToResponse(saved);
    }

    /** Notice period required by company policy. Shorter notice is allowed but flagged to HR. */
    public static final int NOTICE_MONTHS = 1;
    private static final int MAX_LETTER_LENGTH = 10000;

    private static final java.time.format.DateTimeFormatter EMAIL_DATE =
            java.time.format.DateTimeFormatter.ofPattern("d MMMM yyyy");

    /**
     * Emails every active Super Admin and Admin (HR). Sent in the background once the resignation
     * is saved, so a mail problem never blocks or undoes the employee's submission.
     */
    private void emailHrAboutNewResignation(Resignation r, EmployeeProfile employee, String employeeName, Long employeeUserId) {
        List<String> recipients = new java.util.ArrayList<>();
        for (Role role : new Role[]{Role.SUPERADMIN, Role.ADMIN}) {
            for (User u : userRepository.findByRole(role)) {
                if (u.isDeactivated() || u.getEmail() == null || u.getEmail().isBlank()) continue;
                if (u.getId().equals(employeeUserId)) continue;
                if (!recipients.contains(u.getEmail())) recipients.add(u.getEmail());
            }
        }
        if (recipients.isEmpty()) return;

        String code = employee.getEmployeeCode() == null || employee.getEmployeeCode().isBlank()
                ? "Not added" : employee.getEmployeeCode();
        String department = employee.getDepartment() != null && employee.getDepartment().getName() != null
                ? employee.getDepartment().getName() : "Not added";
        String type = r.getResignationType() == null ? "Not given"
                : r.getResignationType().name().charAt(0) + r.getResignationType().name().substring(1).toLowerCase();
        long noticeDays = java.time.temporal.ChronoUnit.DAYS.between(r.getResignationDate(), r.getLastWorkingDay());
        String subject = "Resignation submitted: " + employeeName;
        String html = resignationEmailHtml(employeeName, code, department, type,
                r.getResignationDate().format(EMAIL_DATE), r.getLastWorkingDay().format(EMAIL_DATE),
                noticeDays, r.getReason());

        sendEmailsAfterCommit(recipients, subject, html);
    }

    /** Sends in the background after the change is saved, so mail problems never block or undo it. */
    private void sendEmailsAfterCommit(List<String> recipients, String subject, String html) {
        if (recipients.isEmpty()) return;
        Runnable send = () -> java.util.concurrent.CompletableFuture.runAsync(() -> {
            for (String to : recipients) {
                try {
                    emailService.sendHtmlMessage(to, subject, html);
                } catch (Exception ex) {
                    org.slf4j.LoggerFactory.getLogger(ResignationService.class)
                            .warn("Resignation email not sent: {}", ex.getMessage());
                }
            }
        });
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void afterCommit() { send.run(); }
                    });
        } else {
            send.run();
        }
    }

    private void emailEmployeeAboutDecision(Resignation r, EmployeeProfile emp, String empName) {
        User account = emp.getUser();
        if (account == null || account.isDeactivated() || account.getEmail() == null || account.getEmail().isBlank()) return;
        boolean approved = r.getStatus() == ResignationStatus.APPROVED;
        java.util.function.Function<String, String> esc = s -> org.springframework.web.util.HtmlUtils.htmlEscape(s == null ? "" : s);
        String comments = r.getHrComments() == null || r.getHrComments().isBlank() ? null : r.getHrComments();
        String colour = approved ? "#059669" : "#e11d48";
        String title = approved ? "Your resignation has been approved" : "Your resignation was not approved";
        String body = approved
                ? "HR has approved your resignation. Your last working day is <strong>"
                        + esc.apply(r.getLastWorkingDay().format(EMAIL_DATE))
                        + "</strong>. Please open My Resignation in the HRM to see your offboarding checklist."
                : "HR has reviewed your resignation and did not approve it. Please speak to HR if you have questions.";
        String html = """
                <!DOCTYPE html><html><body style="font-family:Arial,sans-serif;color:#111827">
                <div style="max-width:600px;margin:0 auto;padding:20px">
                  <div style="background:%s;color:#fff;padding:18px 20px;border-radius:8px 8px 0 0">
                    <h2 style="margin:0;font-size:20px">%s</h2>
                  </div>
                  <div style="background:#f9fafb;padding:20px;border-radius:0 0 8px 8px">
                    <p style="margin-top:0">Dear %s,</p>
                    <p>%s</p>
                    %s
                    <p>Open <a href="https://jcatsolutions-hrm.vercel.app/dashboard/employee/resignation">My Resignation in the HRM</a>.</p>
                    <p>Regards,<br>HR, JCAT Solutions</p>
                  </div>
                </div></body></html>
                """.formatted(colour, title, esc.apply(empName), body,
                comments == null ? "" : "<p style=\"margin:14px 0 6px;font-weight:600\">HR comments</p>"
                        + "<div style=\"background:#fff;border:1px solid #e5e7eb;border-radius:8px;padding:12px;white-space:pre-wrap\">"
                        + esc.apply(comments) + "</div>");
        sendEmailsAfterCommit(List.of(account.getEmail()), title, html);
    }

    private static String resignationEmailHtml(String name, String code, String department, String type,
                                               String submitted, String lastDay, long noticeDays, String letter) {
        java.util.function.Function<String, String> esc = s -> org.springframework.web.util.HtmlUtils.htmlEscape(s == null ? "" : s);
        String notice = noticeDays + (noticeDays == 1 ? " day" : " days");
        String row = "<tr><td style=\"padding:6px 12px 6px 0;color:#6b7280\">%s</td><td style=\"padding:6px 0;font-weight:600\">%s</td></tr>";
        return """
                <!DOCTYPE html><html><body style="font-family:Arial,sans-serif;color:#111827">
                <div style="max-width:600px;margin:0 auto;padding:20px">
                  <div style="background:#e11d48;color:#fff;padding:18px 20px;border-radius:8px 8px 0 0">
                    <h2 style="margin:0;font-size:20px">New resignation submitted</h2>
                  </div>
                  <div style="background:#f9fafb;padding:20px;border-radius:0 0 8px 8px">
                    <p style="margin-top:0"><strong>%s</strong> has submitted a resignation. It is waiting for HR review.</p>
                    <table style="border-collapse:collapse;font-size:14px">%s%s%s%s%s%s</table>
                    <p style="margin:18px 0 6px;font-weight:600">Letter</p>
                    <div style="background:#fff;border:1px solid #e5e7eb;border-radius:8px;padding:14px;white-space:pre-wrap;font-size:14px;line-height:1.5">%s</div>
                    <p style="margin-top:18px">Open <a href="https://jcatsolutions-hrm.vercel.app/dashboard/admin/resignations">Resignations in the HRM</a> to approve or reject it.</p>
                  </div>
                  <p style="text-align:center;font-size:12px;color:#6b7280">JCAT Solutions HRM</p>
                </div></body></html>
                """.formatted(esc.apply(name),
                row.formatted("Employee ID", esc.apply(code)),
                row.formatted("Department", esc.apply(department)),
                row.formatted("Type", esc.apply(type)),
                row.formatted("Submitted on", esc.apply(submitted)),
                row.formatted("Last working day", esc.apply(lastDay)),
                row.formatted("Notice given", esc.apply(notice)),
                esc.apply(letter));
    }

    // ─────────────────────────────────────────────────────
    // GET all resignations (HR view)
    // ─────────────────────────────────────────────────────
    @Transactional(readOnly = true)
    public List<ResignationDto.Response> getAllResignations() {
        return resignationRepository.findAll()
                .stream().map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    // ─────────────────────────────────────────────────────
    // GET by status
    // ─────────────────────────────────────────────────────
    @Transactional(readOnly = true)
    public List<ResignationDto.Response> getByStatus(ResignationStatus status) {
        return resignationRepository.findByStatus(status)
                .stream().map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    // ─────────────────────────────────────────────────────
    // GET by employee
    // ─────────────────────────────────────────────────────
    @Transactional(readOnly = true)
    public List<ResignationDto.Response> getByEmployee(Long employeeId) {
        return resignationRepository.findByEmployeeProfile_Id(employeeId)
                .stream().map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    // ─────────────────────────────────────────────────────
    // GET single resignation
    // ─────────────────────────────────────────────────────
    @Transactional(readOnly = true)
    public ResignationDto.Response getById(Long id) {
        return mapToResponse(findResignationById(id));
    }


    // APPROVE / REJECT by HR

    @Transactional
    public ResignationDto.Response processResignation(
            Long id, ResignationDto.ApprovalRequest request, Long approvedByUserId) {

        Resignation resignation = findResignationById(id);

        if (resignation.getStatus() != ResignationStatus.PENDING) {
            throw new BadRequestException("Only PENDING resignations can be approved or rejected");
        }
        if (request.getStatus() != ResignationStatus.APPROVED && request.getStatus() != ResignationStatus.REJECTED) {
            throw new BadRequestException("Choose Approve or Reject.");
        }

        User approver = userRepository.findById(approvedByUserId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "User not found: " + approvedByUserId));

        resignation.setStatus(request.getStatus());
        resignation.setHrComments(request.getHrComments());
        resignation.setIsEligibleForRehire(request.getIsEligibleForRehire());
        if (request.getNoticePeriodEndDate() != null) {
            resignation.setNoticePeriodEndDate(request.getNoticePeriodEndDate());
        }
        resignation.setApprovedBy(approver);
        resignation.setApprovedAt(LocalDateTime.now());

        if (request.getStatus() == ResignationStatus.APPROVED) {
            generateDefaultOffboardingTasks(resignation);
        }

        Resignation saved = resignationRepository.save(resignation);

        EmployeeProfile emp = employeeProfileRepository
                .findByIdWithUser(saved.getEmployeeProfile().getId())
                .orElse(saved.getEmployeeProfile());

        Long   empUserId = getUserId(emp);
        String empName   = emp.getFirstName() + " " + emp.getLastName();

        if (empUserId != null) {
            if (request.getStatus() == ResignationStatus.APPROVED) {
                notificationService.createNotification(
                        empUserId,
                        "Your resignation has been approved by HR. Your last working day is "
                                + saved.getLastWorkingDay()
                                + ". Please check your offboarding tasks.",
                        NOTIF_TYPE,
                        approvedByUserId,
                        saved.getId()
                );
            } else if (request.getStatus() == ResignationStatus.REJECTED) {
                notificationService.createNotification(
                        empUserId,
                        "Your resignation request has been rejected by HR"
                                + (request.getHrComments() != null
                                ? ". Reason: " + request.getHrComments()
                                : "") + ".",
                        NOTIF_TYPE,
                        approvedByUserId,
                        saved.getId()
                );
            }
        }
        emailEmployeeAboutDecision(saved, emp, empName);

        return mapToResponse(saved);
    }

    // WITHDRAW a resignation (by employee)

    @Transactional
    public ResignationDto.Response withdrawResignation(Long id, String reason, boolean byHr) {
        Resignation resignation = findResignationById(id);

        ResignationStatus status = resignation.getStatus();
        if (status != ResignationStatus.PENDING && status != ResignationStatus.APPROVED) {
            throw new BadRequestException("Only a pending or approved resignation can be withdrawn.");
        }
        if (status == ResignationStatus.APPROVED && !byHr) {
            throw new BadRequestException("HR has already approved your resignation. Please contact HR to withdraw it.");
        }

        resignation.setStatus(ResignationStatus.WITHDRAWN);
        resignation.setHrComments((byHr ? "Withdrawn by HR. Reason: " : "Withdrawn by employee. Reason: ") + reason);

        Resignation saved = resignationRepository.save(resignation);

        EmployeeProfile emp = employeeProfileRepository
                .findByIdWithUser(saved.getEmployeeProfile().getId())
                .orElse(saved.getEmployeeProfile());

        Long   empUserId = getUserId(emp);
        String empName   = emp.getFirstName() + " " + emp.getLastName();

        if (empUserId != null) {
            notificationService.createNotification(
                    empUserId,
                    "Your resignation has been successfully withdrawn.",
                    NOTIF_TYPE,
                    empUserId,
                    saved.getId()
            );
        }

        notifyAllHr(
                empName + " has withdrawn their resignation.",
                empUserId,
                saved.getId()
        );

        return mapToResponse(saved);
    }

    // ─────────────────────────────────────────────────────
    // COMPLETE offboarding
    // ─────────────────────────────────────────────────────
    @Transactional
    public ResignationDto.Response completeOffboarding(Long id) {
        Resignation resignation = findResignationById(id);

        long pendingTasks = offboardingTaskRepository
                .countByResignationIdAndTaskStatus(id, OffboardingTaskStatus.PENDING);

        if (pendingTasks > 0) {
            throw new BadRequestException(
                    "Cannot complete offboarding — " + pendingTasks + " tasks still pending");
        }

        resignation.setStatus(ResignationStatus.COMPLETED);
        resignation.setIsNoticePeriodServed(true);

        Resignation saved = resignationRepository.save(resignation);

        EmployeeProfile emp = employeeProfileRepository
                .findByIdWithUser(saved.getEmployeeProfile().getId())
                .orElse(saved.getEmployeeProfile());

        Long   empUserId = getUserId(emp);
        String empName   = emp.getFirstName() + " " + emp.getLastName();

        if (empUserId != null) {
            notificationService.createNotification(
                    empUserId,
                    "Your offboarding process has been completed. "
                            + "Thank you for your service. We wish you all the best!",
                    NOTIF_TYPE,
                    empUserId,
                    saved.getId()
            );
        }

        notifyAllHr(
                "Offboarding for " + empName + " has been completed successfully.",
                empUserId,
                saved.getId()
        );

        return mapToResponse(saved);
    }

    @Transactional(readOnly = true)
    public Page<ResignationDto.Response> getPaged(ResignationStatus status, Pageable pageable) {
        return resignationRepository
                .findAllPaged(status, pageable)
                .map(this::mapToResponse);
    }

    // ─────────────────────────────────────────────────────
    // AUTO-GENERATE default offboarding checklist
    // ─────────────────────────────────────────────────────
    private void generateDefaultOffboardingTasks(Resignation resignation) {
        LocalDate lastDay = resignation.getLastWorkingDay();

        List<OffboardingTask> defaultTasks = List.of(
                buildTask(resignation, "Return Laptop & Accessories",
                        "Collect all IT equipment from employee",
                        OffboardingTaskCategory.IT, lastDay),
                buildTask(resignation, "Revoke System Access",
                        "Disable email, VPN, and all system accounts",
                        OffboardingTaskCategory.IT, lastDay),
                buildTask(resignation, "Conduct Exit Interview",
                        "Schedule and conduct formal exit interview",
                        OffboardingTaskCategory.HR, lastDay),
                buildTask(resignation, "Process Final Settlement",
                        "Calculate and process final salary, leave encashment",
                        OffboardingTaskCategory.FINANCE, lastDay),
                buildTask(resignation, "Collect ID Card & Access Badge",
                        "Retrieve office ID and any access cards",
                        OffboardingTaskCategory.ADMIN, lastDay),
                buildTask(resignation, "Knowledge Transfer",
                        "Ensure all pending work is documented and handed over",
                        OffboardingTaskCategory.MANAGER, lastDay),
                buildTask(resignation, "Issue Experience Letter",
                        "Prepare and issue relieving/experience letter",
                        OffboardingTaskCategory.HR, lastDay),
                buildTask(resignation, "Expense Claims Clearance",
                        "Settle all pending expense reimbursements",
                        OffboardingTaskCategory.FINANCE, lastDay),
                buildTask(resignation, "NDA & IP Reminder",
                        "Send NDA and IP agreement reminders to employee",
                        OffboardingTaskCategory.LEGAL, lastDay)
        );

        offboardingTaskRepository.saveAll(defaultTasks);
    }


    // HELPER — safely get User ID from EmployeeProfile

    private Long getUserId(EmployeeProfile emp) {
        return (emp != null && emp.getUser() != null) ? emp.getUser().getId() : null;
    }


    // HELPER — notify all HR/ADMIN users

    private void notifyAllHr(String message, Long triggeredByUserId, Long referenceId) {
        List<User> hr = new java.util.ArrayList<>(userRepository.findByRole(Role.ADMIN));
        hr.addAll(userRepository.findByRole(Role.SUPERADMIN));
        hr.forEach(hrUser -> notificationService.createNotification(
                        hrUser.getId(),
                        message,
                        NOTIF_TYPE,
                        triggeredByUserId,
                        referenceId
                ));
    }

    // ─────────────────────────────────────────────────────
    // HELPER — build a single OffboardingTask
    // ─────────────────────────────────────────────────────
    private OffboardingTask buildTask(Resignation resignation, String name,
                                      String desc, OffboardingTaskCategory category, LocalDate dueDate) {
        return OffboardingTask.builder()
                .resignation(resignation)
                .employee(resignation.getEmployeeProfile())
                .taskName(name)
                .taskDescription(desc)
                .category(category)
                .taskStatus(OffboardingTaskStatus.PENDING)
                .dueDate(dueDate)
                .build();
    }

    // ─────────────────────────────────────────────────────
    // HELPER — find or throw
    // ─────────────────────────────────────────────────────
    private Resignation findResignationById(Long id) {
        return resignationRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Resignation not found with id: " + id));
    }

    // ─────────────────────────────────────────────────────
    // MAPPER — Entity → Response DTO
    // ─────────────────────────────────────────────────────
    private ResignationDto.Response mapToResponse(Resignation r) {
        long total     = offboardingTaskRepository.countByResignationId(r.getId());
        long completed = offboardingTaskRepository
                .countByResignationIdAndTaskStatus(r.getId(), OffboardingTaskStatus.COMPLETED);

        EmployeeProfile emp = r.getEmployeeProfile();

        return ResignationDto.Response.builder()
                .id(r.getId())
                .employeeId(emp.getId())
                .employeeName(emp.getFirstName() + " " + emp.getLastName())
                .employeeCode(emp.getEmployeeCode())
                .employeeDepartment(emp.getDepartment() != null
                        ? emp.getDepartment().getName() : null)
                .employeePosition(emp.getPosition() != null
                        ? emp.getPosition().getTitle() : null)
                .resignationDate(r.getResignationDate())
                .lastWorkingDay(r.getLastWorkingDay())
                .noticePeriodEndDate(r.getNoticePeriodEndDate())
                .reason(r.getReason())
                .resignationType(r.getResignationType())
                .status(r.getStatus())
                .hrComments(r.getHrComments())
                .managerComments(r.getManagerComments())
                .isNoticePeriodServed(r.getIsNoticePeriodServed())
                .isEligibleForRehire(r.getIsEligibleForRehire())
                .approvedByName(r.getApprovedBy() != null
                        ? r.getApprovedBy().getName() : null)
                .approvedAt(r.getApprovedAt())
                .createdAt(r.getCreatedAt())
                .totalTasks((int) total)
                .completedTasks((int) completed)
                .pendingTasks((int) (total - completed))
                .build();
    }
}