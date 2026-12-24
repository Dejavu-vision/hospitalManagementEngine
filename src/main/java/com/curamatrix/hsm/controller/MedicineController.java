package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.dto.MedicineSearchDto;
import com.curamatrix.hsm.dto.request.MedicineRequest;
import com.curamatrix.hsm.dto.response.MedicineResponse;
import com.curamatrix.hsm.entity.MedicineAuditLog;
import com.curamatrix.hsm.service.MedicineService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Centralized hospital Medicine Catalogue API.
 * Read/search: DOCTOR, PHARMACIST, ADMIN, SUPER_ADMIN
 * Write/import/status/audit: ADMIN, SUPER_ADMIN
 */
@Slf4j
@RestController
@RequestMapping("/api/medicines")
@RequiredArgsConstructor
@Tag(name = "7. Medicine Catalogue", description = "Hospital medicine catalogue CRUD, bulk import, audit logs, and doctor search")
public class MedicineController {

    private final MedicineService medicineService;

    @GetMapping("/search")
    @PreAuthorize("hasAnyRole('DOCTOR', 'PHARMACIST', 'ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Search Active Medicines", description = "Searches active hospital & shared medicines across name, generic name, brand, composition, manufacturer, category, and strength.")
    public ResponseEntity<List<MedicineSearchDto>> searchMedicines(
            @RequestParam(value = "query", required = false, defaultValue = "") String query) {
        return ResponseEntity.ok(medicineService.searchMedicines(query));
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'DOCTOR', 'PHARMACIST', 'SUPER_ADMIN')")
    @Operation(summary = "List Medicine Catalogue", description = "Searchable and filterable list of medicines for Service Catalogue and pharmacy management.")
    public ResponseEntity<List<MedicineResponse>> listMedicines(
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String form,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) Boolean active) {
        return ResponseEntity.ok(medicineService.listMedicines(search, form, category, active));
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Create Medicine")
    public ResponseEntity<MedicineResponse> createMedicine(@Valid @RequestBody MedicineRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(medicineService.createMedicine(request));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Update Medicine")
    public ResponseEntity<MedicineResponse> updateMedicine(
            @PathVariable Long id,
            @Valid @RequestBody MedicineRequest request) {
        return ResponseEntity.ok(medicineService.updateMedicine(id, request));
    }

    @PatchMapping("/{id}/status")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Activate or Deactivate Medicine")
    public ResponseEntity<MedicineResponse> setMedicineStatus(
            @PathVariable Long id,
            @RequestParam boolean active) {
        return ResponseEntity.ok(medicineService.setMedicineActive(id, active));
    }

    @PostMapping("/bulk")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Bulk Import Medicines", description = "Imports up to 1,000 medicines with duplicate detection, validation, and audit logging.")
    public ResponseEntity<Map<String, Object>> bulkImportMedicines(
            @RequestBody List<MedicineRequest> requests) {
        log.info("Bulk medicine import received {} row(s)", requests != null ? requests.size() : 0);
        return ResponseEntity.ok(medicineService.bulkImportMedicines(requests));
    }

    @GetMapping("/audit-logs")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Medicine Catalogue Audit Logs")
    public ResponseEntity<List<MedicineAuditLog>> getAuditLogs() {
        return ResponseEntity.ok(medicineService.getAuditLogs());
    }
}
