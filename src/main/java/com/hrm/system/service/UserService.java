package com.hrm.system.service;

import java.time.LocalDateTime;
import com.hrm.system.dto.UserDTO;
import com.hrm.system.model.ProbationStatus;
import com.hrm.system.model.User;
import com.hrm.system.repository.UserRepository;
import com.hrm.system.repository.ResignationRepository;
import com.hrm.system.repository.DocumentRepository;
import com.hrm.system.repository.AuditLogRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

@Service
@Transactional
public class UserService implements UserDetailsService {

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private LeaveBalanceService leaveBalanceService;

    @Autowired
    private ResignationRepository resignationRepository;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private com.hrm.system.repository.EmployeeProfileRepository employeeProfileRepository;

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    private static org.springframework.web.server.ResponseStatusException status(
            org.springframework.http.HttpStatus code, String message) {
        return new org.springframework.web.server.ResponseStatusException(code, message);
    }

    private User findUser(Long id) {
        return userRepository.findById(id)
                .orElseThrow(() -> status(org.springframework.http.HttpStatus.NOT_FOUND, "User not found"));
    }

    private static boolean callerIsSuperadmin() {
        org.springframework.security.core.Authentication auth =
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> "ROLE_SUPERADMIN".equals(a.getAuthority()));
    }

    /** The account to act on. Admins manage everyone except Super Admins. */
    public User getManageableUser(Long id) {
        User user = findUser(id);
        if (user.getRole() == com.hrm.system.model.Role.SUPERADMIN && !callerIsSuperadmin()) {
            throw status(org.springframework.http.HttpStatus.FORBIDDEN, "Only a Super Admin can change a Super Admin account.");
        }
        return user;
    }

    private static void requireMayGrant(com.hrm.system.model.Role role) {
        if (role == com.hrm.system.model.Role.SUPERADMIN && !callerIsSuperadmin()) {
            throw status(org.springframework.http.HttpStatus.FORBIDDEN, "Only a Super Admin can make someone a Super Admin.");
        }
    }

    /** Active Super Admins other than the given user. */
    private long otherActiveSuperadmins(Long exceptId) {
        return userRepository.findByRole(com.hrm.system.model.Role.SUPERADMIN).stream()
                .filter(u -> !u.getId().equals(exceptId) && u.isEnabled() && !u.isDeactivated())
                .count();
    }

    /** Refuses an email that another account already uses (ignoring case and spaces). */
    private String requireFreeEmail(String email, Long ownId) {
        String clean = email == null ? "" : email.trim().toLowerCase();
        if (clean.isEmpty() || !clean.contains("@")) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "A valid email is required");
        }
        boolean taken = ownId == null
                ? userRepository.existsByEmailIgnoreCase(clean)
                : userRepository.existsByEmailIgnoreCaseAndIdNot(clean, ownId);
        if (taken) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT, "Another account already uses this email");
        }
        return clean;
    }

    public UserDTO createUser(User request) {
        requireMayGrant(request.getRole());
        // Copied into a new account, so an id in the request can never overwrite an existing one.
        User user = new User();
        user.setName(request.getName());
        user.setEmail(request.getEmail());
        user.setPassword(request.getPassword());
        user.setRole(request.getRole());
        user.setBasicSalary(request.getBasicSalary());
        user.setProbationStatus(request.getProbationStatus());
        user.setProbationStartDate(request.getProbationStartDate());
        user.setProbationEndDate(request.getProbationEndDate());
        user.setWebCheckInAllowed(request.isWebCheckInAllowed());
        user.setOutsideAccessAllowed(request.isOutsideAccessAllowed());
        user.setEmail(requireFreeEmail(user.getEmail(), null));
        AuthService.requirePasswordLength(user.getPassword());
        user.setName(user.getName() == null ? null : user.getName().trim());
        if (user.getName() == null || user.getName().isEmpty()) {
            throw status(org.springframework.http.HttpStatus.BAD_REQUEST, "Name is required");
        }
        if (user.getRole() == null) {
            user.setRole(com.hrm.system.model.Role.EMPLOYEE);
        }
        user.setPassword(passwordEncoder.encode(user.getPassword()));
        // HR created this account, so there is no email to verify. HR chose the password,
        // so the person picks their own at first sign-in.
        user.setEnabled(true);
        user.setDeactivatedAt(null);
        user.setDeactivatedBy(null);
        user.setMustChangePassword(true);
        User savedUser = userRepository.save(user);
        leaveBalanceService.initializeBalancesForUser(savedUser, LocalDate.now().getYear());
        // Probation starts when HR saves the employee profile with a joining date.
        return convertToDTO(savedUser);
    }

    public List<UserDTO> getAllUsers() {
        java.util.Map<Long, com.hrm.system.model.EmployeeProfile> profiles = new java.util.HashMap<>();
        for (com.hrm.system.model.EmployeeProfile p : employeeProfileRepository.findAllWithDepartmentAndPosition()) {
            profiles.put(p.getUser().getId(), p);
        }
        return userRepository.findAll()
                .stream()
                .map(u -> convertToDTO(u, profiles.get(u.getId())))
                .collect(Collectors.toList());
    }

    public UserDTO getUserById(Long id) {
        User user = userRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("User not found with ID " + id));
        return convertToDTO(user);
    }

    public UserDTO getUserByEmail(String email) {
        String cleanEmail = email != null ? email.trim() : "";
        User user = userRepository.findByEmailIgnoreCase(cleanEmail)
                .orElseThrow(() -> new RuntimeException("User not found with email " + email));
        return convertToDTO(user);
    }

    public UserDTO updateUser(Long id, User userDetails) {
        User existingUser = getManageableUser(id);
        requireMayGrant(userDetails.getRole());

        if (userDetails.getName() != null && !userDetails.getName().isBlank()) {
            existingUser.setName(userDetails.getName().trim());
        }
        if (userDetails.getEmail() != null) {
            existingUser.setEmail(requireFreeEmail(userDetails.getEmail(), id));
        }

        if (userDetails.getPassword() != null && !userDetails.getPassword().isEmpty()) {
            existingUser.setPassword(passwordEncoder.encode(userDetails.getPassword()));
            existingUser.setPasswordChangedAt(LocalDateTime.now());
        }

        com.hrm.system.model.Role newRole = userDetails.getRole();
        if (newRole != null && newRole != existingUser.getRole()) {
            Long me = currentUserId();
            if (id.equals(me)) {
                throw status(org.springframework.http.HttpStatus.BAD_REQUEST, "You cannot change your own role.");
            }
            if (existingUser.getRole() == com.hrm.system.model.Role.SUPERADMIN && otherActiveSuperadmins(id) == 0) {
                throw status(org.springframework.http.HttpStatus.CONFLICT, "This is the only active Super Admin. Make someone else Super Admin first.");
            }
            existingUser.setRole(newRole);
        }

        // Probation dates and status, when the form sends them (employees only).
        if (existingUser.getRole() == com.hrm.system.model.Role.EMPLOYEE
                && (userDetails.getProbationStatus() != null || userDetails.getProbationStartDate() != null
                    || userDetails.getProbationEndDate() != null)) {
            if (userDetails.getProbationStartDate() != null && userDetails.getProbationEndDate() != null
                    && userDetails.getProbationEndDate().isBefore(userDetails.getProbationStartDate())) {
                throw status(org.springframework.http.HttpStatus.BAD_REQUEST, "Probation end date must be after the start date.");
            }
            existingUser.setProbationStartDate(userDetails.getProbationStartDate());
            existingUser.setProbationEndDate(userDetails.getProbationEndDate());
            existingUser.setProbationStatus(userDetails.getProbationStatus());
        }
        return convertToDTO(userRepository.save(existingUser));
    }

    public UserDTO updateProfile(Long id, String name, String email) {
        User existingUser = userRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("User not found with ID " + id));

        if (name != null && !name.isBlank()) {
            existingUser.setName(name.trim());
        }
        if (email != null && !email.isBlank()) {
            existingUser.setEmail(requireFreeEmail(email, id));
        }

        return convertToDTO(userRepository.save(existingUser));
    }

    // ─── Deactivate / activate ──────────────────────────────────────────────

    private static Long currentUserId() {
        org.springframework.security.core.Authentication auth =
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof com.hrm.system.security.CustomUserDetails d) {
            return d.getId();
        }
        return null;
    }

    /** Stops the person signing in (existing sessions end at once) but keeps all their records. */
    public UserDTO deactivateUser(Long id) {
        User user = getManageableUser(id);
        Long me = currentUserId();
        if (id.equals(me)) {
            throw status(org.springframework.http.HttpStatus.BAD_REQUEST, "You cannot deactivate your own account.");
        }
        if (user.isDeactivated()) {
            return convertToDTO(user);
        }
        if (user.getRole() == com.hrm.system.model.Role.SUPERADMIN && otherActiveSuperadmins(id) == 0) {
            throw status(org.springframework.http.HttpStatus.CONFLICT, "This is the only active Super Admin and cannot be deactivated.");
        }
        user.setEnabled(false);
        user.setDeactivatedAt(LocalDateTime.now());
        user.setDeactivatedBy(me);
        user.setVerificationCode(null);
        user.setVerificationExpiry(null);
        user.setResetPasswordCode(null);
        user.setResetPasswordExpiry(null);
        user.setPresenceStatus("offline");
        return convertToDTO(userRepository.save(user));
    }

    /** Lets a deactivated person sign in again, or switches on an account whose email was never verified. */
    public UserDTO activateUser(Long id) {
        User user = getManageableUser(id);
        boolean neverVerified = !user.isEnabled() && !user.isDeactivated();
        user.setEnabled(true);
        user.setDeactivatedAt(null);
        user.setDeactivatedBy(null);
        user.setVerificationCode(null);
        user.setVerificationExpiry(null);
        user.setVerificationAttempts(0);
        User saved = userRepository.save(user);
        if (neverVerified) {
            leaveBalanceService.initializeBalancesForUser(saved, LocalDate.now().getYear());
        }
        return convertToDTO(saved);
    }

    // ─── Password set by HR ─────────────────────────────────────

    /** Sets a new password, signs the person out everywhere, and makes them choose their own next time. */
    public void setPasswordByAdmin(Long id, String newPassword) {
        User user = getManageableUser(id);
        if (id.equals(currentUserId())) {
            throw status(org.springframework.http.HttpStatus.BAD_REQUEST, "Change your own password in Settings.");
        }
        if (user.isDeactivated()) {
            throw status(org.springframework.http.HttpStatus.CONFLICT, "Reactivate this account before resetting its password.");
        }
        AuthService.requirePasswordLength(newPassword);
        user.setPassword(passwordEncoder.encode(newPassword));
        user.setPasswordChangedAt(LocalDateTime.now());
        user.setMustChangePassword(true);
        user.setResetPasswordCode(null);
        user.setResetPasswordExpiry(null);
        user.setResetPasswordAttempts(0);
        userRepository.save(user);
    }

    // ─── Delete (only accounts without any history) ─────────────────────────

    private long countFor(String entity, String field, Long userId) {
        return entityManager.createQuery(
                        "SELECT COUNT(x) FROM " + entity + " x WHERE x." + field + ".id = :id", Long.class)
                .setParameter("id", userId)
                .getSingleResult();
    }

    /**
     * What would be lost by deleting this account. Deleting a user also deletes their attendance,
     * leave and payroll rows, so any of these blocks the delete.
     */
    @Transactional(readOnly = true)
    public java.util.Map<String, Object> deleteCheck(Long id) {
        getManageableUser(id);
        java.util.List<String> history = new java.util.ArrayList<>();
        long n;
        if ((n = countFor("Attendance", "user", id)) > 0) history.add(n + " attendance " + (n == 1 ? "record" : "records"));
        if ((n = countFor("Leave", "user", id)) > 0) history.add(n + " leave " + (n == 1 ? "request" : "requests"));
        if ((n = countFor("Payroll", "user", id)) > 0) history.add(n + (n == 1 ? " payslip" : " payslips"));
        if ((n = countFor("AttendanceSummary", "employee", id)) > 0) history.add(n + " monthly attendance " + (n == 1 ? "summary" : "summaries"));
        if ((n = countFor("AttendanceCorrectionRequest", "user", id)) > 0) history.add(n + " attendance " + (n == 1 ? "correction" : "corrections"));
        if ((n = countFor("PayrollPeriod", "lockedBy", id)) > 0) history.add(n + " locked payroll " + (n == 1 ? "period" : "periods"));
        java.util.Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("canDelete", history.isEmpty() && !id.equals(currentUserId()));
        result.put("history", history);
        return result;
    }

    public void deleteUser(Long id) {
        User user = getManageableUser(id);
        if (id.equals(currentUserId())) {
            throw status(org.springframework.http.HttpStatus.BAD_REQUEST, "You cannot delete your own account.");
        }
        if (user.getRole() == com.hrm.system.model.Role.SUPERADMIN && otherActiveSuperadmins(id) == 0) {
            throw status(org.springframework.http.HttpStatus.CONFLICT, "This is the only active Super Admin and cannot be deleted.");
        }
        @SuppressWarnings("unchecked")
        java.util.List<String> history = (java.util.List<String>) deleteCheck(id).get("history");
        if (!history.isEmpty()) {
            throw status(org.springframework.http.HttpStatus.CONFLICT,
                    user.getName() + " has " + String.join(", ", history)
                            + ". Deleting would erase them. Deactivate the account instead.");
        }
        
        // Nullify foreign keys referencing this user in other tables before deleting
        resignationRepository.nullifyApprovedBy(id);
        documentRepository.nullifyUploadedBy(id);
        auditLogRepository.nullifyPerformedBy(id);
        
        userRepository.delete(user);
    }

    public void changePassword(Long id, String oldPassword, String newPassword) {
        User user = userRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("User not found with ID " + id));

        if (oldPassword == null || !passwordEncoder.matches(oldPassword, user.getPassword())) {
            throw new RuntimeException("Old password is incorrect");
        }
        if (newPassword == null || newPassword.length() < 8) {
            throw new RuntimeException("New password must be at least 8 characters.");
        }

        user.setPassword(passwordEncoder.encode(newPassword));
        user.setPasswordChangedAt(LocalDateTime.now());
        user.setMustChangePassword(false);
        userRepository.save(user);
    }

    public List<UserDTO> getUsersOnProbation() {
        return userRepository.findByProbationStatus(ProbationStatus.ON_PROBATION)
                .stream()
                .map(this::convertToDTO)
                .collect(Collectors.toList());
    }

    public List<UserDTO> getUsersPendingProbationConfirmation() {
        return userRepository.findByProbationStatus(ProbationStatus.COMPLETED)
                .stream()
                .map(this::convertToDTO)
                .collect(Collectors.toList());
    }

    private UserDTO convertToDTO(User user) {
        return convertToDTO(user, null);
    }

    private UserDTO convertToDTO(User user, com.hrm.system.model.EmployeeProfile profile) {
        UserDTO dto = new UserDTO();
        dto.setId(user.getId());
        dto.setName(user.getName());
        dto.setEmail(user.getEmail());
        dto.setRole(user.getRole());
        dto.setProbationStartDate(user.getProbationStartDate());
        dto.setProbationEndDate(user.getProbationEndDate());
        dto.setProbationStatus(user.getProbationStatus());
        dto.setWebCheckInAllowed(user.isWebCheckInAllowed());
        dto.setOutsideAccessAllowed(user.isOutsideAccessAllowed());
        dto.setAccountStatus(user.isDeactivated() ? "DEACTIVATED" : user.isEnabled() ? "ACTIVE" : "UNVERIFIED");
        dto.setDeactivatedAt(user.getDeactivatedAt());
        dto.setMustChangePassword(user.isMustChangePassword());
        dto.setLastSeenAt(user.getLastSeenAt());
        if (user.getLastSeenAt() != null) {
            dto.setLastSeenMinutesAgo(Math.max(0, java.time.Duration.between(user.getLastSeenAt(), LocalDateTime.now()).toMinutes()));
        }
        dto.setCreatedAt(user.getCreatedAt());
        if (profile != null) {
            dto.setEmployeeCode(profile.getEmployeeCode());
            dto.setDepartmentName(profile.getDepartment() != null ? profile.getDepartment().getName() : null);
            dto.setPositionTitle(profile.getPosition() != null ? profile.getPosition().getTitle() : null);
        }
        return dto;
    }

    /** Admin-only: enable or disable web-based check-in for a specific employee. */
    public UserDTO updateWebCheckInAccess(Long userId, boolean allowed) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found with ID " + userId));
        user.setWebCheckInAllowed(allowed);
        return convertToDTO(userRepository.save(user));
    }

    /** Admin-only: enable or disable access outside Office Wi-Fi for a specific employee. */
    public UserDTO updateOutsideAccess(Long userId, boolean allowed) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found with ID " + userId));
        user.setOutsideAccessAllowed(allowed);
        return convertToDTO(userRepository.save(user));
    }

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        String cleanUsername = username != null ? username.trim() : "";
        // Names are not unique, so accounts are only ever resolved by email or id.
        User user = userRepository.findByEmailIgnoreCase(cleanUsername)
                .orElseThrow(() -> new UsernameNotFoundException("User not found"));
        return new com.hrm.system.security.CustomUserDetails(user);
    }

    public com.hrm.system.security.CustomUserDetails loadUserDetailsById(Long id) {
        User user = userRepository.findById(id)
                .orElseThrow(() -> new UsernameNotFoundException("User not found"));
        return new com.hrm.system.security.CustomUserDetails(user);
    }
}