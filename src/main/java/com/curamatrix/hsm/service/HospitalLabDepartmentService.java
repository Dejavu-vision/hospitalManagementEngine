package com.curamatrix.hsm.service;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.lab.HospitalLabDepartmentDto;
import com.curamatrix.hsm.entity.HospitalLabDepartment;
import com.curamatrix.hsm.exception.DuplicateResourceException;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.HospitalLabDepartmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class HospitalLabDepartmentService {

    private final HospitalLabDepartmentRepository repository;
    private final LabAuditService auditService;

    @Transactional(readOnly = true)
    public List<HospitalLabDepartmentDto> list(boolean activeOnly) {
        Long tenantId = TenantContext.getTenantId();
        List<HospitalLabDepartment> list = activeOnly
                ? repository.findByTenantIdAndActiveTrueOrderByNameAsc(tenantId)
                : repository.findByTenantIdOrderByNameAsc(tenantId);
        return list.stream().map(this::toDto).toList();
    }

    @Transactional
    public HospitalLabDepartmentDto save(Long id, HospitalLabDepartmentDto req) {
        Long tenantId = TenantContext.getTenantId();
        String code = req.getCode().trim().toUpperCase().replace(" ", "_");
        HospitalLabDepartment dept;
        boolean isCreate = (id == null);

        if (isCreate) {
            if (repository.findByCodeAndTenantId(code, tenantId).isPresent()) {
                throw new DuplicateResourceException("HospitalLabDepartment", "code", code);
            }
            dept = HospitalLabDepartment.builder().code(code).build();
            dept.setTenantId(tenantId);
        } else {
            dept = repository.findByIdAndTenantId(id, tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("HospitalLabDepartment", "id", id));
            if (!dept.getCode().equals(code) && repository.findByCodeAndTenantId(code, tenantId).isPresent()) {
                throw new DuplicateResourceException("HospitalLabDepartment", "code", code);
            }
            dept.setCode(code);
        }

        dept.setName(req.getName().trim());
        dept.setDescription(req.getDescription());
        dept.setHeadName(req.getHeadName());
        dept.setTurnaroundHours(req.getTurnaroundHours());
        if (req.getActive() != null) dept.setActive(req.getActive());

        HospitalLabDepartment saved = repository.save(dept);
        auditService.record(tenantId, "HospitalLabDepartment", saved.getId(), isCreate ? "CREATE" : "UPDATE",
                (isCreate ? "Created" : "Updated") + " lab department " + saved.getName(), null, saved.getCode());
        return toDto(saved);
    }

    public HospitalLabDepartmentDto toDto(HospitalLabDepartment d) {
        if (d == null) return null;
        return HospitalLabDepartmentDto.builder()
                .id(d.getId())
                .code(d.getCode())
                .name(d.getName())
                .description(d.getDescription())
                .headName(d.getHeadName())
                .turnaroundHours(d.getTurnaroundHours())
                .active(d.isActive())
                .build();
    }
}
