package com.curamatrix.hsm.service;

import com.curamatrix.hsm.dto.request.CreateUserRequest;
import com.curamatrix.hsm.dto.request.UpdateUserRequest;
import com.curamatrix.hsm.dto.response.UserResponse;
import com.curamatrix.hsm.entity.*;
import com.curamatrix.hsm.enums.RoleName;
import com.curamatrix.hsm.enums.Shift;
import com.curamatrix.hsm.enums.SubscriptionPlan;
import com.curamatrix.hsm.exception.DuplicateResourceException;
import com.curamatrix.hsm.exception.QuotaExceededException;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.*;
import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.security.SecurityAccessHelper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class UserManagementService {

    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final DoctorRepository doctorRepository;
    private final ReceptionistRepository receptionistRepository;
    private final DepartmentRepository departmentRepository;
    private final TenantRepository tenantRepository;
    private final PasswordEncoder passwordEncoder;
    private final AccessControlService accessControlService;
    private final EmployeeIdGeneratorService employeeIdGeneratorService;
    private final SecurityAccessHelper accessGuard;
    private final CustomRoleRepository customRoleRepository;

    // ─── Create ──────────────────────────────────────────────────

    @Transactional
    public UserResponse createUser(CreateUserRequest request, Long targetTenantId) {
        Long tenantId = targetTenantId != null ? targetTenantId : TenantContext.getTenantId();
        if (tenantId == null) {
            throw new IllegalStateException("Tenant context is missing. Please login again.");
        }

        CustomRole customRole = null;
        RoleName effectiveRoleName = request.getRole();
        if (request.getCustomRoleId() != null) {
            customRole = customRoleRepository.findByIdAndTenantId(request.getCustomRoleId(), tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("CustomRole", "id", request.getCustomRoleId()));
            effectiveRoleName = customRole.getBaseRole();
        }

        final RoleName finalRoleName = effectiveRoleName;
        accessGuard.assertCanManageRole(finalRoleName);
        Role role = roleRepository.findByName(finalRoleName)
                .orElseThrow(() -> new ResourceNotFoundException("Role", "name", finalRoleName));

        Set<Role> roles = new HashSet<>();
        roles.add(role);

        // ─── Quota enforcement: check user limit ────────────────
        Tenant tenant = tenantRepository.findById(tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Tenant", "id", tenantId));

        SubscriptionPlan plan = SubscriptionPlan.valueOf(tenant.getSubscriptionPlan());
        if (!plan.isUnlimited("users")) {
            long currentUsers = userRepository.countByTenantId(tenantId);
            if (currentUsers >= tenant.getMaxUsers()) {
                throw new QuotaExceededException(
                        "User creation limit reached. Your plan allows a maximum of " +

                                tenant.getMaxUsers() + " users. " +
                                "Please upgrade your subscription to add more users.");
            }
        }

        String normalizedEmail = request.getEmail() != null ? request.getEmail().trim().toLowerCase() : "";
        request.setEmail(normalizedEmail);

        Optional<User> existingOpt = userRepository.findByEmailIgnoreCase(normalizedEmail);
        if (existingOpt.isPresent()) {
            return reactivateOrRejectExistingUser(existingOpt.get(), request, role, tenantId);
        }

        String generatedEmployeeId = employeeIdGeneratorService.generateEmployeeId(tenantId, effectiveRoleName);

        User user = User.builder()
                .email(normalizedEmail)
                .password(passwordEncoder.encode(request.getPassword()))
                .fullName(request.getFullName())
                .employeeId(generatedEmployeeId)
                .phone(request.getPhone())
                .isActive(true)
                .roles(roles)
                .build();
        user.setTenantId(tenantId);

        user = userRepository.save(user);
        log.info("User created: {} with role: {}", user.getEmail(), request.getRole());

        // Apply custom role pages or explicit extra page access
        Set<String> extraPages = request.getAllowedPageKeys();
        if ((extraPages == null || extraPages.isEmpty()) && customRole != null && customRole.getPageKeys() != null
                && !customRole.getPageKeys().isEmpty()) {
            extraPages = customRole.getPageKeys();
        }
        if (extraPages != null && !extraPages.isEmpty()) {
            accessControlService.setUserPages(user.getId(), user.getTenantId(), extraPages, user.getId());
        }

        // Create role-specific profile
        if (request.getRole() == RoleName.ROLE_DOCTOR) {
            createDoctorProfile(user, request);
        } else if (request.getRole() == RoleName.ROLE_RECEPTIONIST) {
            createReceptionistProfile(user, request);
        }

        return mapToResponse(user);
    }

    private UserResponse reactivateOrRejectExistingUser(User existingUser,
            CreateUserRequest request,
            Role role,
            Long tenantId) {
        if (Boolean.TRUE.equals(existingUser.getIsActive())) {
            throw new DuplicateResourceException("User", "email", request.getEmail());
        }
        if (!tenantId.equals(existingUser.getTenantId())) {
            throw new DuplicateResourceException(
                    "Email already exists in another hospital: " + request.getEmail());
        }

        existingUser.setIsActive(true);
        existingUser.setFullName(request.getFullName());
        existingUser.setPhone(request.getPhone());
        existingUser.setPassword(passwordEncoder.encode(request.getPassword()));
        existingUser.setRoles(Set.of(role));

        if (existingUser.getEmployeeId() == null || existingUser.getEmployeeId().isBlank()) {
            existingUser.setEmployeeId(employeeIdGeneratorService.generateEmployeeId(tenantId, request.getRole()));
        }

        User user = userRepository.save(existingUser);
        log.info("Reactivated user: {} with role: {}", user.getEmail(), request.getRole());

        if (request.getRole() == RoleName.ROLE_DOCTOR) {
            createOrUpdateDoctorProfile(user, request);
        } else if (request.getRole() == RoleName.ROLE_RECEPTIONIST) {
            createOrUpdateReceptionistProfile(user, request);
        }

        return mapToResponse(user);
    }

    // ─── Update ──────────────────────────────────────────────────

    private User findUserScoped(Long id) {
        User user = userRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("User", "id", id));
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean isSuperAdmin = auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> "ROLE_SUPER_ADMIN".equals(a.getAuthority()));
        Long tenantId = TenantContext.getTenantId();
        if (!isSuperAdmin && tenantId != null && !Objects.equals(user.getTenantId(), tenantId)) {
            throw new AccessDeniedException("Cross-tenant user access denied");
        }
        return user;
    }

    @Transactional
    public UserResponse updateUser(Long id, UpdateUserRequest request) {
        User user = findUserScoped(id);

        if (request.getFullName() != null && !request.getFullName().isBlank()) {
            user.setFullName(request.getFullName());
        }
        if (request.getEmail() != null && !request.getEmail().isBlank()) {
            String newEmail = request.getEmail().trim().toLowerCase();
            if (!newEmail.equals(user.getEmail())) {
                Long currentUserId = user.getId();
                userRepository.findByEmailIgnoreCase(newEmail)
                        .filter(existing -> !existing.getId().equals(currentUserId))
                        .ifPresent(existing -> {
                            throw new DuplicateResourceException("User", "email", newEmail);
                        });
                user.setEmail(newEmail);
            }
        }
        if (request.getPhone() != null) {
            user.setPhone(request.getPhone());
        }
        if (request.getPassword() != null && !request.getPassword().isBlank()) {
            user.setPassword(passwordEncoder.encode(request.getPassword()));
        }

        // Handle role change if provided
        if (request.getRole() != null) {
            Role newRole = roleRepository.findByName(request.getRole())
                    .orElseThrow(() -> new ResourceNotFoundException("Role", "name", request.getRole()));
            user.setRoles(new HashSet<>(Set.of(newRole)));
        }

        user = userRepository.save(user);

        // Update or create doctor profile if this user is a doctor and doctor fields
        // are provided
        String primaryRole = user.getRoles().stream().findFirst().map(r -> r.getName().name()).orElse("");
        final User savedUser = user;
        if ("ROLE_DOCTOR".equals(primaryRole)) {
            Doctor doctor = doctorRepository.findByUserId(savedUser.getId())
                    .orElseGet(() -> Doctor.builder().user(savedUser).build());
            boolean changed = false;
            if (request.getQualification() != null) {
                doctor.setQualification(request.getQualification());
                changed = true;
            }
            if (request.getLicenseNumber() != null) {
                doctor.setLicenseNumber(request.getLicenseNumber());
                changed = true;
            }
            if (request.getExperience() != null) {
                doctor.setExperienceYears(request.getExperience());
                changed = true;
            }
            if (request.isConsultationFeeProvided()) {
                doctor.setConsultationFee(
                        request.getConsultationFee() != null ? BigDecimal.valueOf(request.getConsultationFee()) : null);
                changed = true;
            }
            if (request.getDepartmentId() != null) {
                Department dept = departmentRepository.findById(request.getDepartmentId())
                        .orElseThrow(
                                () -> new ResourceNotFoundException("Department", "id", request.getDepartmentId()));
                doctor.setDepartment(dept);
                changed = true;
            }
            if (changed || doctor.getId() == null) {
                doctorRepository.save(doctor);
                log.info("Doctor profile saved for user: {}", savedUser.getEmail());
            }
        }

        // Update shift for shift-based roles
        if (request.getShift() != null && !request.getShift().isBlank()) {
            try {
                com.curamatrix.hsm.enums.Shift shift = com.curamatrix.hsm.enums.Shift
                        .valueOf(request.getShift().toUpperCase());
                receptionistRepository.findByUserId(savedUser.getId()).ifPresentOrElse(
                        rec -> {
                            rec.setShift(shift);
                            receptionistRepository.save(rec);
                        },
                        () -> {
                            Receptionist rec = Receptionist.builder()
                                    .user(savedUser)
                                    .employeeId(savedUser.getEmployeeId())
                                    .shift(shift)
                                    .build();
                            receptionistRepository.save(rec);
                        });
            } catch (IllegalArgumentException e) {
                log.warn("Invalid shift provided during user update: {}", request.getShift());
            }
        }

        log.info("User updated: {}", user.getEmail());
        return mapToResponse(user);
    }

    // ─── Role Management ─────────────────────────────────────────

    @Transactional
    public UserResponse addRole(Long userId, RoleName roleName) {
        accessGuard.assertCanManageRole(roleName);
        User user = findUserScoped(userId);
        Role role = roleRepository.findByName(roleName)
                .orElseThrow(() -> new ResourceNotFoundException("Role", "name", roleName));

        user.getRoles().add(role);
        user = userRepository.save(user);
        log.info("Role {} added to user {}", roleName, user.getEmail());
        return mapToResponse(user);
    }

    @Transactional
    public UserResponse removeRole(Long userId, RoleName roleName) {
        accessGuard.assertCanManageRole(roleName);
        User user = findUserScoped(userId);

        boolean removed = user.getRoles().removeIf(r -> r.getName() == roleName);
        if (!removed) {
            throw new ResourceNotFoundException("User does not have role: " + roleName);
        }
        if (user.getRoles().isEmpty()) {
            throw new IllegalArgumentException("Cannot remove the last role. A user must have at least one role.");
        }

        user = userRepository.save(user);
        log.info("Role {} removed from user {}", roleName, user.getEmail());
        return mapToResponse(user);
    }

    @Transactional
    public UserResponse setRoles(Long userId, Set<RoleName> roleNames) {
        if (roleNames == null || roleNames.isEmpty()) {
            throw new IllegalArgumentException("At least one role is required.");
        }
        accessGuard.assertCanManageRoles(roleNames);
        User user = findUserScoped(userId);

        Set<Role> newRoles = new HashSet<>();
        for (RoleName rn : roleNames) {
            Role role = roleRepository.findByName(rn)
                    .orElseThrow(() -> new ResourceNotFoundException("Role", "name", rn));
            newRoles.add(role);
        }

        user.setRoles(newRoles);
        user = userRepository.save(user);
        log.info("Roles set for user {}: {}", user.getEmail(), roleNames);
        return mapToResponse(user);
    }

    // ─── Activate / Deactivate ───────────────────────────────────

    @Transactional
    public void deactivateUser(Long id) {
        User user = findUserScoped(id);
        user.setIsActive(false);
        userRepository.save(user);
        log.info("User deactivated: {}", user.getEmail());
    }

    @Transactional
    public void activateUser(Long id) {
        User user = findUserScoped(id);
        user.setIsActive(true);
        userRepository.save(user);
        log.info("User activated: {}", user.getEmail());
    }

    // ─── Delete (soft: deactivate + clear pages) ─────────────────

    @Transactional
    public void deleteUser(Long id, Long actorUserId) {
        User user = findUserScoped(id);

        // Clear user-specific page overrides
        accessControlService.resetUserPages(user.getId(), user.getTenantId(), actorUserId);

        // Soft-delete: deactivate
        user.setIsActive(false);
        userRepository.save(user);
        log.info("User soft-deleted (deactivated + pages cleared): {}", user.getEmail());
    }

    // ─── Read ────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<UserResponse> getAllUsers() {
        return userRepository.findAll().stream()
                .map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    /**
     * Get all users belonging to a specific tenant (hospital).
     */
    @Transactional(readOnly = true)
    public List<UserResponse> getUsersByTenantId(Long tenantId) {
        return userRepository.findAllByTenantId(tenantId).stream()
                .map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public UserResponse getUserById(Long id) {
        User user = findUserScoped(id);
        return mapToResponse(user);
    }

    // ─── Audit Log ───────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<UserAccessAudit> getAuditLog(Long userId) {
        User user = findUserScoped(userId);
        return accessControlService.getAuditLog(userId, user.getTenantId());
    }

    // ─── Helpers ─────────────────────────────────────────────────

    private void createDoctorProfile(User user, CreateUserRequest request) {
        createOrUpdateDoctorProfile(user, request);
    }

    private void createOrUpdateDoctorProfile(User user, CreateUserRequest request) {
        if (request.getDepartmentId() == null || request.getLicenseNumber() == null) {
            throw new IllegalArgumentException(
                    "Doctor profile requires: departmentId, licenseNumber");
        }

        Department department = departmentRepository.findById(request.getDepartmentId())
                .orElseThrow(() -> new ResourceNotFoundException("Department", "id", request.getDepartmentId()));

        Doctor doctor = doctorRepository.findByUserId(user.getId()).orElse(Doctor.builder().user(user).build());
        doctor.setDepartment(department);
        doctor.setLicenseNumber(request.getLicenseNumber());
        doctor.setQualification(request.getQualification());
        doctor.setExperienceYears(request.getExperienceYears());
        // consultationFee is optional — null means use department rate from Service
        // Catalog
        doctor.setConsultationFee(request.getConsultationFee() != null
                ? BigDecimal.valueOf(request.getConsultationFee())
                : null);

        doctorRepository.save(doctor);
        log.info("Doctor profile created for user: {}", user.getEmail());
    }

    private void createReceptionistProfile(User user, CreateUserRequest request) {
        createOrUpdateReceptionistProfile(user, request);
    }

    private void createOrUpdateReceptionistProfile(User user, CreateUserRequest request) {
        Receptionist receptionist = receptionistRepository.findByUserId(user.getId())
                .orElse(Receptionist.builder().user(user).build());
        receptionist.setEmployeeId(user.getEmployeeId());
        receptionist.setShift(request.getShift() != null ? Shift.valueOf(request.getShift()) : null);

        receptionistRepository.save(receptionist);
        log.info("Receptionist profile created for user: {}", user.getEmail());
    }

    private UserResponse mapToResponse(User user) {
        String primaryRole = user.getRoles().stream()
                .findFirst()
                .map(r -> r.getName().name())
                .orElse("NONE");

        Set<String> roleNames = user.getRoles().stream()
                .map(r -> r.getName().name())
                .collect(Collectors.toSet());

        // Compute effective page keys
        Set<String> effectivePageKeys = accessControlService.computeEffectivePageKeys(user);

        UserResponse.UserResponseBuilder builder = UserResponse.builder()
                .id(user.getId())
                .email(user.getEmail())
                .fullName(user.getFullName())
                .employeeId(user.getEmployeeId())
                .phone(user.getPhone())
                .isActive(user.getIsActive())
                .role(primaryRole)
                .roles(roleNames)
                .pageKeys(new ArrayList<>(effectivePageKeys))
                .tenantId(user.getTenantId())
                .createdAt(user.getCreatedAt());

        // Populate doctor-specific fields if this user is a doctor
        if ("ROLE_DOCTOR".equals(primaryRole)) {
            doctorRepository.findByUserId(user.getId()).ifPresent(doctor -> {
                builder.qualification(doctor.getQualification())
                        .licenseNumber(doctor.getLicenseNumber())
                        .experienceYears(doctor.getExperienceYears())
                        .consultationFee(doctor.getConsultationFee())
                        .departmentId(doctor.getDepartment() != null ? doctor.getDepartment().getId() : null)
                        .departmentName(doctor.getDepartment() != null ? doctor.getDepartment().getName() : null);
            });
        }

        // Populate shift for shift-based roles
        if (List.of("ROLE_RECEPTIONIST", "ROLE_NURSE", "ROLE_LAB_STAFF", "ROLE_LAB_TECH").contains(primaryRole)) {
            receptionistRepository.findByUserId(user.getId())
                    .ifPresent(r -> builder.shift(r.getShift() != null ? r.getShift().name() : null));
        }

        return builder.build();
    }
}
