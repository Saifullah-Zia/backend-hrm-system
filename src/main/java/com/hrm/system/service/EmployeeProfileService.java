package com.hrm.system.service;

import com.hrm.system.dto.EmployeeProfileDto;
import com.hrm.system.model.Department;
import com.hrm.system.model.EmployeeProfile;
import com.hrm.system.model.Position;
import com.hrm.system.model.Resignation;
import com.hrm.system.model.User;
import com.hrm.system.repository.DepartmentRepository;
import com.hrm.system.repository.DocumentRepository;
import com.hrm.system.repository.EmployeeProfileRepository;
import com.hrm.system.repository.OffboardingTaskRepository;
import com.hrm.system.repository.PositionRepository;
import com.hrm.system.repository.ResignationRepository;
import com.hrm.system.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.data.domain.Pageable;
import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class EmployeeProfileService {

    private final EmployeeProfileRepository employeeProfileRepository;
    private final UserRepository userRepository;
    private final DepartmentRepository departmentRepository;
    private final PositionRepository positionRepository;
    private final ResignationRepository resignationRepository;
    private final OffboardingTaskRepository offboardingTaskRepository;
    private final DocumentRepository documentRepository;
    private final ProbationService probationService;
    private final LeavePolicyService leavePolicyService;


    // MAPPER  Entity DTO

    // MAPPER  Entity DTO

    private EmployeeProfileDto toDto(EmployeeProfile profile) {
        return toDto(profile, true); // Admin creating/updating should receive the full DTO they just submitted
    }

    private EmployeeProfileDto toDto(EmployeeProfile profile, boolean revealSalary) {
        EmployeeProfileDto dto = new EmployeeProfileDto();
        dto.setId(profile.getId());
        dto.setUserId(profile.getUser() != null ? profile.getUser().getId() : null);
        dto.setFirstName(profile.getFirstName());
        dto.setLastName(profile.getLastName());
        dto.setPhone(profile.getPhone());
        dto.setAddress(profile.getAddress());
        dto.setDateOfBirth(profile.getDateOfBirth());
        dto.setJoiningDate(profile.getJoiningDate());
        dto.setCnicNumber(profile.getCnicNumber());
        dto.setProfilePicture(profile.getProfilePicture());
        dto.setEmergencyContactName(profile.getEmergencyContactName());
        dto.setEmergencyContactPhone(profile.getEmergencyContactPhone());
        dto.setDepartmentId(profile.getDepartment() != null ? profile.getDepartment().getId() : null);
        dto.setPositionId(profile.getPosition() != null ? profile.getPosition().getId() : null);
        dto.setEmploymentStatus(profile.getEmploymentStatus());
        dto.setEmployeeCode(profile.getEmployeeCode());
        dto.setBiometricPersonId(profile.getBiometricPersonId());
        dto.setBasicSalary(revealSalary ? profile.getBasicSalary() : null);
        dto.setCreatedAt(profile.getCreatedAt());
        dto.setUpdatedAt(profile.getUpdatedAt());
        dto.setCreatedBy(profile.getCreatedBy());
        dto.setUpdatedBy(profile.getUpdatedBy());
        return dto;
    }


    // MAPPER  DTO  Entity

    private EmployeeProfile toEntity(EmployeeProfileDto dto) {
        EmployeeProfile profile = new EmployeeProfile();

        User user = userRepository.findById(dto.getUserId())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "User not found with ID: " + dto.getUserId()));
        profile.setUser(user);

        if (dto.getDepartmentId() != null) {
            Department dept = departmentRepository.findById(dto.getDepartmentId())
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND, "Department not found with ID: " + dto.getDepartmentId()));
            profile.setDepartment(dept);
        }

        if (dto.getPositionId() != null) {
            Position position = positionRepository.findById(dto.getPositionId())
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND, "Position not found with ID: " + dto.getPositionId()));
            profile.setPosition(position);
        }

        profile.setFirstName(dto.getFirstName());
        profile.setLastName(dto.getLastName());
        profile.setPhone(dto.getPhone());
        profile.setAddress(dto.getAddress());
        profile.setDateOfBirth(dto.getDateOfBirth());
        profile.setJoiningDate(dto.getJoiningDate());
        profile.setCnicNumber(dto.getCnicNumber());
        profile.setProfilePicture(dto.getProfilePicture());
        profile.setEmergencyContactName(dto.getEmergencyContactName());
        profile.setEmergencyContactPhone(dto.getEmergencyContactPhone());
        profile.setEmploymentStatus(dto.getEmploymentStatus());
        profile.setEmployeeCode(checkedEmployeeCode(dto.getEmployeeCode(), null));
        profile.setBiometricPersonId(dto.getBiometricPersonId());
        profile.setBasicSalary(dto.getBasicSalary());

        return profile;
    }

    /** Trims the company employee ID (blank becomes null) and refuses odd characters or an ID someone else has. */
    private String checkedEmployeeCode(String raw, Long ownProfileId) {
        String code = raw == null ? "" : raw.trim();
        if (code.isEmpty()) return null;
        if (code.length() > 30 || !code.matches("[A-Za-z0-9][A-Za-z0-9 ._/-]*")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Employee ID can have up to 30 letters, numbers, spaces and . _ / - and must start with a letter or number.");
        }
        for (EmployeeProfile other : employeeProfileRepository.findByEmployeeCodeIgnoreCase(code)) {
            if (!other.getId().equals(ownProfileId)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Employee ID " + code + " is already used by "
                        + (other.getFirstName() + " " + other.getLastName()).trim() + ".");
            }
        }
        return code;
    }

    // ─────────────────────────────────────────────────────
    // GET ALL
    // ─────────────────────────────────────────────────────
    @Transactional(readOnly = true)
    public List<EmployeeProfileDto> getAll() {
        return getAll(false);
    }

    @Transactional(readOnly = true)
    public List<EmployeeProfileDto> getAll(boolean revealSalary) {
        return employeeProfileRepository.findAllWithUsers()
                .stream()
                .map(p -> toDto(p, revealSalary))
                .collect(Collectors.toList());
    }

    // ─────────────────────────────────────────────────────
    // GET BY PROFILE ID
    // ─────────────────────────────────────────────────────
    public EmployeeProfileDto getById(Long id) {
        return getById(id, false);
    }

    public EmployeeProfileDto getById(Long id, boolean revealSalary) {
        EmployeeProfile profile = employeeProfileRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Employee profile not found with ID: " + id));
        return toDto(profile, revealSalary);
    }

    // ─────────────────────────────────────────────────────
    // GET BY USER ID
    // ─────────────────────────────────────────────────────
    public EmployeeProfileDto getByUserId(Long userId) {
        return getByUserId(userId, false);
    }

    public EmployeeProfileDto getByUserId(Long userId, boolean revealSalary) {
        EmployeeProfile profile = employeeProfileRepository.findByUserId(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Profile not found for user ID: " + userId));
        return toDto(profile, revealSalary);
    }

    // ─────────────────────────────────────────────────────
    // GET CURRENT LOGGED-IN USER'S PROFILE
    // ─────────────────────────────────────────────────────
    public EmployeeProfileDto getMe() {
        var auth = SecurityContextHolder.getContext().getAuthentication();

        if (auth == null || !auth.isAuthenticated())
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Not authenticated");

        String identifier = ((UserDetails) auth.getPrincipal()).getUsername();

        User user = userRepository.findByEmailIgnoreCase(identifier != null ? identifier.trim() : "")
                .orElseGet(() -> userRepository.findByName(identifier != null ? identifier.trim() : "")
                        .orElseThrow(() -> new ResponseStatusException(
                                HttpStatus.UNAUTHORIZED, "User not found")));

        return employeeProfileRepository.findByUserId(user.getId())
                .map(p -> toDto(p, true))
                .orElse(null);
    }



    // CREATE also starts probation automatically

    @Transactional
    public EmployeeProfileDto create(EmployeeProfileDto dto) {
        if (employeeProfileRepository.findByUserId(dto.getUserId()).isPresent())
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Profile already exists for user ID: " + dto.getUserId());

        if (dto.getFirstName() == null || dto.getFirstName().isBlank()
                || dto.getLastName() == null || dto.getLastName().isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "First name and last name are required.");
        }

        if (dto.getEmploymentStatus() == null) {
            dto.setEmploymentStatus(com.hrm.system.model.EmploymentStatus.ACTIVE);
        }

        EmployeeProfile profile = toEntity(dto);
        EmployeeProfile saved = employeeProfileRepository.save(profile);

        // Sync basicSalary to User separately to avoid Hibernate cascade recursion
        if (dto.getBasicSalary() != null && saved.getUser() != null) {
            User user = saved.getUser();
            user.setBasicSalary(dto.getBasicSalary());
            userRepository.save(user);
        }

        // ✅ MODIFIED: Pass the joiningDate to the probation service
        probationService.startProbation(saved.getUser(), saved.getJoiningDate());
        leavePolicyService.ensureEligibilityBalancesForUser(saved.getUser());

        return toDto(saved);
    }


    // ─────────────────────────────────────────────────────
    // UPDATE
    // ─────────────────────────────────────────────────────
    @Transactional
    public EmployeeProfileDto update(Long id, EmployeeProfileDto dto) {
        EmployeeProfile profile = employeeProfileRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Employee profile not found with ID: " + id));

        if (dto.getDepartmentId() != null) {
            Department dept = departmentRepository.findById(dto.getDepartmentId())
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND, "Department not found with ID: " + dto.getDepartmentId()));
            profile.setDepartment(dept);
        }

        if (dto.getPositionId() != null) {
            Position position = positionRepository.findById(dto.getPositionId())
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND, "Position not found with ID: " + dto.getPositionId()));
            profile.setPosition(position);
        }

        if (dto.getFirstName() != null) profile.setFirstName(dto.getFirstName());
        if (dto.getLastName()  != null) profile.setLastName(dto.getLastName());

        profile.setPhone(dto.getPhone());
        profile.setAddress(dto.getAddress());
        profile.setDateOfBirth(dto.getDateOfBirth());
        profile.setJoiningDate(dto.getJoiningDate());
        profile.setCnicNumber(dto.getCnicNumber());
        profile.setProfilePicture(dto.getProfilePicture());
        profile.setEmergencyContactName(dto.getEmergencyContactName());
        profile.setEmergencyContactPhone(dto.getEmergencyContactPhone());
        profile.setEmploymentStatus(dto.getEmploymentStatus());
        if (dto.getEmployeeCode() != null) profile.setEmployeeCode(checkedEmployeeCode(dto.getEmployeeCode(), id));
        profile.setBiometricPersonId(dto.getBiometricPersonId());
        profile.setBasicSalary(dto.getBasicSalary() != null ? dto.getBasicSalary() : profile.getBasicSalary());
        probationService.updateProbation(profile.getUser(), dto.getJoiningDate());

        EmployeeProfile saved = employeeProfileRepository.save(profile);

        // Sync basicSalary to User separately to avoid Hibernate cascade recursion
        if (dto.getBasicSalary() != null && saved.getUser() != null) {
            User user = saved.getUser();
            user.setBasicSalary(dto.getBasicSalary());
            userRepository.save(user);
        }

        leavePolicyService.ensureEligibilityBalancesForUser(saved.getUser());

        return toDto(saved);
    }

    @Transactional(readOnly = true)
    public Page<EmployeeProfileDto> getPaged(String search, Long departmentId, Pageable pageable) {
        return getPaged(search, departmentId, pageable, false);
    }

    @Transactional(readOnly = true)
    public Page<EmployeeProfileDto> getPaged(String search, Long departmentId, Pageable pageable, boolean revealSalary) {
        // Convert to lowercase and add wildcards in Java
        String searchParam = (search == null || search.trim().isEmpty())
                ? null
                : "%" + search.trim().toLowerCase() + "%";

        return employeeProfileRepository
                .findAllPaged(searchParam, departmentId, pageable)
                .map(p -> toDto(p, revealSalary));
    }

    // ─────────────────────────────────────────────────────
    // DELETE CHECK: deleting a profile also removes its documents and
    // resignation records, so those block the delete.
    // ─────────────────────────────────────────────────────
    @Transactional(readOnly = true)
    public java.util.Map<String, Object> deleteCheck(Long id) {
        employeeProfileRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Employee profile not found"));
        java.util.List<String> records = new java.util.ArrayList<>();
        long docs = documentRepository.countByEmployeeProfile_Id(id);
        if (docs > 0) records.add(docs + (docs == 1 ? " document" : " documents"));
        long resignations = resignationRepository.findByEmployeeProfile_Id(id).size();
        if (resignations > 0) records.add(resignations + (resignations == 1 ? " resignation record" : " resignation records"));
        java.util.Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("canDelete", records.isEmpty());
        result.put("records", records);
        return result;
    }

    /** Changes only the employment status (Active, Inactive, Terminated); nothing else on the profile. */
    @Transactional
    public EmployeeProfileDto updateStatus(Long id, String status) {
        EmployeeProfile profile = employeeProfileRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Employee profile not found"));
        com.hrm.system.model.EmploymentStatus next;
        try {
            next = com.hrm.system.model.EmploymentStatus.valueOf(status == null ? "" : status.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Status must be ACTIVE, INACTIVE or TERMINATED");
        }
        profile.setEmploymentStatus(next);
        return toDto(employeeProfileRepository.save(profile), false);
    }

    // ─────────────────────────────────────────────────────
    // DELETE: only for profiles without documents or resignations
    // ─────────────────────────────────────────────────────
    @Transactional
    public void delete(Long id) {
        EmployeeProfile profile = employeeProfileRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Employee profile not found with ID: " + id));
        @SuppressWarnings("unchecked")
        java.util.List<String> records = (java.util.List<String>) deleteCheck(id).get("records");
        if (!records.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This profile has " + String.join(" and ", records)
                            + ", which deleting would erase. Mark the employee as Inactive or Terminated instead.");
        }

        // 1. Resignations → offboarding tasks
        List<Resignation> resignations = resignationRepository.findByEmployeeProfile_Id(id);
        for (Resignation r : resignations) {
            offboardingTaskRepository.deleteByResignationId(r.getId());
        }
        resignationRepository.deleteByEmployeeProfile_Id(id);

        // 2. Documents (FK blocks delete if left in place)
        documentRepository.deleteByEmployeeProfile_Id(id);

        User user = profile.getUser();
        if (user != null) {
            // Break User ↔ profile link before delete (avoids Hibernate merge on deleted instance)
            user.setEmployeeProfile(null);
            user.setProbationStartDate(null);
            user.setProbationEndDate(null);
            user.setProbationStatus(null);
            user.setProbationNotificationSent(false);
            userRepository.saveAndFlush(user);
        }

        // 3. Profile row
        employeeProfileRepository.delete(profile);
    }

    // ─────────────────────────────────────────────────────
    // AVATAR UPLOAD & CLEANUP
    // ─────────────────────────────────────────────────────
    @org.springframework.beans.factory.annotation.Value("${app.upload.avatars-dir:uploads/avatars/}")
    private String avatarUploadDir = "uploads/avatars/";
    private final java.util.Map<Long, java.util.List<java.time.Instant>> uploadTimestamps = new java.util.concurrent.ConcurrentHashMap<>();

    private void checkRateLimit(Long userId) {
        java.time.Instant now = java.time.Instant.now();
        java.time.Instant windowStart = now.minusSeconds(300); // 5 minutes
        java.util.List<java.time.Instant> timestamps = uploadTimestamps.computeIfAbsent(userId, k -> new java.util.concurrent.CopyOnWriteArrayList<>());
        timestamps.removeIf(t -> t.isBefore(windowStart));
        if (timestamps.size() >= 10) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Upload rate limit exceeded. Please wait a few minutes.");
        }
        timestamps.add(now);
    }

    @Transactional
    public EmployeeProfileDto uploadAvatar(Long requestingUserId, Long targetUserId, org.springframework.web.multipart.MultipartFile file) {
        if (requestingUserId == null || targetUserId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "User context required.");
        }

        User requestingUser = userRepository.findById(requestingUserId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Requesting user not found."));

        User targetUser = userRepository.findById(targetUserId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Target user not found."));

        // Role Hierarchy Guard: ADMIN cannot edit SUPERADMIN avatar
        if (targetUser.getRole() == com.hrm.system.model.Role.SUPERADMIN
                && requestingUser.getRole() == com.hrm.system.model.Role.ADMIN
                && !requestingUserId.equals(targetUserId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Admins cannot modify SuperAdmin profile pictures.");
        }

        // Rate limiting
        checkRateLimit(requestingUserId);

        // Process & validate image (magic bytes, EXIF stripping, resizing to max 512x512)
        com.hrm.system.util.AvatarImageUtil.ProcessedImage processedImage;
        try {
            processedImage = com.hrm.system.util.AvatarImageUtil.validateAndProcessAvatar(file);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to process image: " + e.getMessage());
        }

        // Find or auto-create EmployeeProfile for targetUser
        EmployeeProfile profile = employeeProfileRepository.findByUserId(targetUserId)
                .orElseGet(() -> {
                    EmployeeProfile p = new EmployeeProfile();
                    p.setUser(targetUser);
                    String[] nameParts = targetUser.getName() != null ? targetUser.getName().split(" ", 2) : new String[]{"User", ""};
                    p.setFirstName(nameParts[0]);
                    p.setLastName(nameParts.length > 1 ? nameParts[1] : "");
                    p.setEmploymentStatus(com.hrm.system.model.EmploymentStatus.ACTIVE);
                    return p;
                });

        // Cleanup old avatar file from disk if present
        deleteOldAvatarFile(profile.getProfilePicture());

        // Save new avatar file
        try {
            java.nio.file.Path uploadDir = java.nio.file.Paths.get(avatarUploadDir);
            if (!java.nio.file.Files.exists(uploadDir)) {
                java.nio.file.Files.createDirectories(uploadDir);
            }
            String fileName = "avatar_" + targetUserId + "_" + java.util.UUID.randomUUID() + processedImage.extension();
            java.nio.file.Path filePath = uploadDir.resolve(fileName);
            java.nio.file.Files.write(filePath, processedImage.data());

            String avatarUrl = "/api/employee-profiles/avatars/" + fileName;
            profile.setProfilePicture(avatarUrl);
            EmployeeProfile saved = employeeProfileRepository.save(profile);

            return toDto(saved, true);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to save avatar image: " + e.getMessage());
        }
    }

    private void deleteOldAvatarFile(String oldUrl) {
        if (oldUrl == null || !oldUrl.startsWith("/api/employee-profiles/avatars/")) {
            return;
        }
        try {
            String fileName = oldUrl.substring("/api/employee-profiles/avatars/".length());
            String safeFileName = java.nio.file.Paths.get(fileName).getFileName().toString();
            java.nio.file.Path oldPath = java.nio.file.Paths.get(avatarUploadDir).resolve(safeFileName);
            java.nio.file.Files.deleteIfExists(oldPath);
        } catch (Exception e) {
            System.err.println("Warning: Failed to delete old avatar file: " + e.getMessage());
        }
    }
}