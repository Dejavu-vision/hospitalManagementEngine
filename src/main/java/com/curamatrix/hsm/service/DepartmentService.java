package com.curamatrix.hsm.service;

import com.curamatrix.hsm.config.CacheConfig;
import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.request.DepartmentRequest;
import com.curamatrix.hsm.dto.response.DoctorWithAvailabilityResponse;
import com.curamatrix.hsm.entity.Department;
import com.curamatrix.hsm.entity.Doctor;
import com.curamatrix.hsm.entity.DoctorAvailability;
import com.curamatrix.hsm.exception.DuplicateResourceException;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.DepartmentRepository;
import com.curamatrix.hsm.repository.DoctorAvailabilityRepository;
import com.curamatrix.hsm.repository.DoctorRepository;
import com.curamatrix.hsm.repository.HospitalServiceRepository;
import com.curamatrix.hsm.entity.HospitalService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class DepartmentService {

    private final DoctorRepository doctorRepository;
    private final DoctorAvailabilityRepository availabilityRepository;
    private final DepartmentRepository departmentRepository;
    private final HospitalServiceRepository hospitalServiceRepository;

    // ─── Department CRUD ─────────────────────────────────────────────────────

    @Cacheable(cacheNames = CacheConfig.CACHE_DEPARTMENTS,
               key = "(#tenantId != null ? #tenantId : 'none') + ':' + #includeInactive")
    public List<Department> getAllDepartments(Long tenantId, boolean includeInactive) {
        Long effectiveTenantId = tenantId != null ? tenantId : requireTenantId();
        return includeInactive
                ? departmentRepository.findByTenantIdOrderByNameAsc(effectiveTenantId)
                : departmentRepository.findByTenantIdAndIsActiveTrueOrderByNameAsc(effectiveTenantId);
    }

    public List<Department> getAllDepartments(boolean includeInactive) {
        return getAllDepartments(requireTenantId(), includeInactive);
    }

    public List<Department> getAllDepartments() {
        return getAllDepartments(requireTenantId(), false);
    }

    public Department getDepartmentById(Long tenantId, Long id) {
        Long effectiveTenantId = tenantId != null ? tenantId : requireTenantId();
        return departmentRepository.findByIdAndTenantId(id, effectiveTenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Department", "id", id));
    }

    public Department getDepartmentById(Long id) {
        return getDepartmentById(requireTenantId(), id);
    }

    @Transactional
    @CacheEvict(cacheNames = CacheConfig.CACHE_DEPARTMENTS, allEntries = true)
    public Department createDepartment(DepartmentRequest request) {
        return createDepartment(requireTenantId(), request);
    }

    @Transactional
    @CacheEvict(cacheNames = CacheConfig.CACHE_DEPARTMENTS, allEntries = true)
    public Department createDepartment(Long tenantId, DepartmentRequest request) {
        Long effectiveTenantId = tenantId != null ? tenantId : requireTenantId();
        String trimmedName = request.getName().trim();
        String trimmedDesc = request.getDescription() != null ? request.getDescription().trim() : null;

        java.util.Optional<Department> existingOpt = departmentRepository.findByNameIgnoreCaseAndTenantId(trimmedName, effectiveTenantId);
        if (existingOpt.isPresent()) {
            Department existing = existingOpt.get();
            if (Boolean.TRUE.equals(existing.getIsActive())) {
                throw new DuplicateResourceException("Department", "name", trimmedName);
            }
            // Reactivate soft-deleted department instead of failing on uk_department_name_tenant
            existing.setName(trimmedName);
            existing.setDescription(trimmedDesc);
            existing.setIsActive(request.getIsActive() != null ? request.getIsActive() : true);
            Department reactivated = departmentRepository.save(existing);
            log.info("Reactivated previously deleted department: {} for tenant: {}", reactivated.getName(), effectiveTenantId);
            return reactivated;
        }

        Department department = Department.builder()
                .name(trimmedName)
                .description(trimmedDesc)
                .isActive(request.getIsActive() != null ? request.getIsActive() : true)
                .build();
        department.setTenantId(effectiveTenantId);

        department = departmentRepository.save(department);
        log.info("Created department: {} for tenant: {}", department.getName(), effectiveTenantId);
        return department;
    }

    @Transactional
    @CacheEvict(cacheNames = CacheConfig.CACHE_DEPARTMENTS, allEntries = true)
    public Department updateDepartment(Long id, DepartmentRequest request) {
        return updateDepartment(requireTenantId(), id, request);
    }

    @Transactional
    @CacheEvict(cacheNames = CacheConfig.CACHE_DEPARTMENTS, allEntries = true)
    public Department updateDepartment(Long tenantId, Long id, DepartmentRequest request) {
        Long effectiveTenantId = tenantId != null ? tenantId : requireTenantId();
        String trimmedName = request.getName().trim();
        String trimmedDesc = request.getDescription() != null ? request.getDescription().trim() : null;

        Department department = departmentRepository.findByIdAndTenantId(id, effectiveTenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Department", "id", id));

        // Check for duplicate name if changed (case-insensitive)
        if (!department.getName().equalsIgnoreCase(trimmedName)) {
            departmentRepository.findByNameIgnoreCaseAndTenantId(trimmedName, effectiveTenantId)
                    .ifPresent(conflict -> {
                        if (!conflict.getId().equals(id)) {
                            if (Boolean.TRUE.equals(conflict.getIsActive())) {
                                throw new DuplicateResourceException("Department", "name", trimmedName);
                            }
                            // Free up name held by an inactive soft-deleted row while preserving FK history
                            conflict.setName(conflict.getName() + "_ARCHIVED_" + conflict.getId());
                            departmentRepository.saveAndFlush(conflict);
                        }
                    });
        }

        department.setName(trimmedName);
        department.setDescription(trimmedDesc);
        if (request.getIsActive() != null) {
            department.setIsActive(request.getIsActive());
        }

        department = departmentRepository.save(department);
        log.info("Updated department: {} for tenant: {}", department.getName(), effectiveTenantId);
        return department;
    }

    private Long requireTenantId() {
        Long tenantId = TenantContext.getTenantId();
        if (tenantId == null) {
            throw new IllegalStateException("Hospital tenant context is required to manage departments.");
        }
        return tenantId;
    }

    @Transactional
    @CacheEvict(cacheNames = {CacheConfig.CACHE_DEPARTMENTS, CacheConfig.CACHE_HOSPITAL_SERVICES}, allEntries = true)
    public void deleteDepartment(Long id) {
        deleteDepartment(requireTenantId(), id);
    }

    @Transactional
    @CacheEvict(cacheNames = {CacheConfig.CACHE_DEPARTMENTS, CacheConfig.CACHE_HOSPITAL_SERVICES}, allEntries = true)
    public void deleteDepartment(Long tenantId, Long id) {
        Long effectiveTenantId = tenantId != null ? tenantId : requireTenantId();
        Department department = departmentRepository.findByIdAndTenantId(id, effectiveTenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Department", "id", id));
        
        // Soft delete the department
        department.setIsActive(false);
        departmentRepository.save(department);

        // Deactivate all services belonging to this department
        List<HospitalService> services = hospitalServiceRepository.findAllByTenantIdAndDepartmentId(effectiveTenantId, id);
        for (HospitalService service : services) {
            service.setActive(false);
        }
        hospitalServiceRepository.saveAll(services);

        log.info("Soft deleted department: {} and deactivated its {} services for tenant: {}", id, services.size(), effectiveTenantId);
    }

    // ─── Doctor Availability ─────────────────────────────────────────────────

    public List<DoctorWithAvailabilityResponse> getDoctorsWithAvailability(Long departmentId) {
        Long tenantId = TenantContext.getTenantId();
        LocalDate today = LocalDate.now();
        List<Doctor> doctors = doctorRepository.findByDepartmentIdAndTenantId(departmentId, tenantId);
        java.util.Map<Long, Boolean> availByDocId = availabilityRepository
                .findByAvailabilityDateAndTenantId(today, tenantId)
                .stream()
                .collect(java.util.stream.Collectors.toMap(
                        da -> da.getDoctor().getId(),
                        da -> Boolean.TRUE.equals(da.getIsPresent()),
                        (a, b) -> a));
        return doctors.stream().map(d -> DoctorWithAvailabilityResponse.builder()
                .doctorId(d.getId())
                .doctorName(d.getUser().getFullName())
                .qualification(d.getQualification())
                .consultationFee(d.getConsultationFee())
                .isPresentToday(availByDocId.getOrDefault(d.getId(), true))
                .build()).collect(Collectors.toList());
    }
}
