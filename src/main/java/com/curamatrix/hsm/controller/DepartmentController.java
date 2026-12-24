package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.request.DepartmentRequest;
import com.curamatrix.hsm.dto.response.DoctorWithAvailabilityResponse;
import com.curamatrix.hsm.entity.Department;
import com.curamatrix.hsm.service.DepartmentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/departments")
@RequiredArgsConstructor
@io.swagger.v3.oas.annotations.tags.Tag(name = "8. Departments", description = "Hospital department management")
public class DepartmentController {

    private final DepartmentService departmentService;

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'RECEPTIONIST', 'SUPER_ADMIN')")
    public ResponseEntity<List<Department>> getAllDepartments(
            @RequestParam(defaultValue = "false") boolean includeInactive,
            @RequestParam(required = false) Long tenantId,
            Authentication authentication) {
        Long effectiveTenantId = resolveEffectiveTenantId(tenantId, authentication);
        return ResponseEntity.ok(departmentService.getAllDepartments(effectiveTenantId, includeInactive));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'RECEPTIONIST', 'SUPER_ADMIN')")
    public ResponseEntity<Department> getDepartmentById(
            @PathVariable Long id,
            @RequestParam(required = false) Long tenantId,
            Authentication authentication) {
        Long effectiveTenantId = resolveEffectiveTenantId(tenantId, authentication);
        return ResponseEntity.ok(departmentService.getDepartmentById(effectiveTenantId, id));
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<Department> createDepartment(
            @Valid @RequestBody DepartmentRequest request,
            @RequestParam(required = false) Long tenantId,
            Authentication authentication) {
        Long effectiveTenantId = resolveEffectiveTenantId(tenantId, authentication);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(departmentService.createDepartment(effectiveTenantId, request));
    }

    @PostMapping("/bulk")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<Map<String, Object>> bulkImportDepartments(
            @RequestBody List<DepartmentRequest> requests,
            @RequestParam(required = false) Long tenantId,
            Authentication authentication) {
        Long effectiveTenantId = resolveEffectiveTenantId(tenantId, authentication);
        return ResponseEntity.ok(departmentService.bulkImportDepartments(effectiveTenantId, requests));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<Department> updateDepartment(
            @PathVariable Long id,
            @Valid @RequestBody DepartmentRequest request,
            @RequestParam(required = false) Long tenantId,
            Authentication authentication) {
        Long effectiveTenantId = resolveEffectiveTenantId(tenantId, authentication);
        return ResponseEntity.ok(departmentService.updateDepartment(effectiveTenantId, id, request));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<Void> deleteDepartment(
            @PathVariable Long id,
            @RequestParam(required = false) Long tenantId,
            Authentication authentication) {
        Long effectiveTenantId = resolveEffectiveTenantId(tenantId, authentication);
        departmentService.deleteDepartment(effectiveTenantId, id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/doctors")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN')")
    public ResponseEntity<List<DoctorWithAvailabilityResponse>> getDoctorsByDepartment(
            @PathVariable Long id) {
        return ResponseEntity.ok(departmentService.getDoctorsWithAvailability(id));
    }

    private Long resolveEffectiveTenantId(Long requestedTenantId, Authentication authentication) {
        boolean isSuperAdmin = authentication != null && authentication.getAuthorities().stream()
                .anyMatch(a -> "ROLE_SUPER_ADMIN".equals(a.getAuthority()));
        if (isSuperAdmin) {
            Long effective = requestedTenantId != null ? requestedTenantId : TenantContext.getTenantId();
            if (effective == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "tenantId is required when managing hospital departments as SUPER_ADMIN");
            }
            return effective;
        }
        Long contextTenantId = TenantContext.getTenantId();
        if (requestedTenantId != null && contextTenantId != null && !requestedTenantId.equals(contextTenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "You cannot access or modify departments for another hospital");
        }
        return contextTenantId;
    }
}
