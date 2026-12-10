package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.lab.LabCategoryDto;
import com.curamatrix.hsm.service.LabCategoryService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequiredArgsConstructor
public class LabCategoryController {

    private final LabCategoryService categoryService;

    // ── Super Admin Global Categories ───────────────────────────────────────

    @GetMapping("/api/super-admin/lab-categories")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<List<LabCategoryDto>> listGlobalCategories(
            @RequestParam(defaultValue = "false") boolean activeOnly) {
        return ResponseEntity.ok(categoryService.listGlobalCategories(activeOnly));
    }

    @PostMapping("/api/super-admin/lab-categories")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<LabCategoryDto> createGlobalCategory(@Valid @RequestBody LabCategoryDto request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(categoryService.saveCategory(null, null, request));
    }

    @PutMapping("/api/super-admin/lab-categories/{id}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<LabCategoryDto> updateGlobalCategory(
            @PathVariable Long id,
            @Valid @RequestBody LabCategoryDto request) {
        return ResponseEntity.ok(categoryService.saveCategory(null, id, request));
    }

    // ── Hospital Visible & Custom Categories ────────────────────────────────

    @GetMapping("/api/lab-categories")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF', 'DOCTOR', 'RECEPTIONIST')")
    public ResponseEntity<List<LabCategoryDto>> listHospitalVisibleCategories(
            @RequestParam(defaultValue = "true") boolean activeOnly) {
        return ResponseEntity.ok(categoryService.listVisibleCategoriesForTenant(
                TenantContext.getTenantId(), activeOnly));
    }

    @PostMapping("/api/lab-categories")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<LabCategoryDto> createHospitalCategory(@Valid @RequestBody LabCategoryDto request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(categoryService.saveCategory(TenantContext.getTenantId(), null, request));
    }

    @PutMapping("/api/lab-categories/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'LAB_STAFF')")
    public ResponseEntity<LabCategoryDto> updateHospitalCategory(
            @PathVariable Long id,
            @Valid @RequestBody LabCategoryDto request) {
        return ResponseEntity.ok(categoryService.saveCategory(TenantContext.getTenantId(), id, request));
    }
}
