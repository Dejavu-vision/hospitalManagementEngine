package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.dto.request.DoctorMedicinePresetRequest;
import com.curamatrix.hsm.dto.response.DoctorMedicinePresetResponse;
import com.curamatrix.hsm.service.DoctorMedicinePresetService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/doctor/medicine-presets")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('DOCTOR', 'ADMIN', 'SUPER_ADMIN')")
@Tag(name = "Doctor Quick Picks & Medicine Bookmarks", description = "Unified reusable Quick Picks (Medicines, Exercises, YouTube Videos, Patient Instructions, Care Plans, Custom) with private and hospital-shared visibility")
public class DoctorMedicinePresetController {

    private final DoctorMedicinePresetService presetService;

    @GetMapping
    @Operation(summary = "List visible Quick Picks (doctor-private + hospital-shared) with optional filters")
    public ResponseEntity<List<DoctorMedicinePresetResponse>> list(
            Authentication auth,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String scope,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String q,
            @RequestParam(required = false, defaultValue = "false") boolean pinnedOnly) {
        return ResponseEntity.ok(presetService.listForDoctor(auth.getName(), type, scope, category, q, pinnedOnly));
    }

    @PostMapping
    @Operation(summary = "Save or update a Quick Pick item (medicine bookmark, exercise, video, instruction, care plan, or custom)")
    public ResponseEntity<?> save(
            Authentication auth,
            @Valid @RequestBody DoctorMedicinePresetRequest request) {
        try {
            return ResponseEntity.status(HttpStatus.CREATED)
                    .body(presetService.upsertForDoctor(auth.getName(), request));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(java.util.Map.of("message", e.getMessage()));
        }
    }

    @PutMapping("/{id}")
    @Operation(summary = "Update an existing Quick Pick item (owner, or admin for hospital-shared items)")
    public ResponseEntity<?> update(
            Authentication auth,
            @PathVariable Long id,
            @Valid @RequestBody DoctorMedicinePresetRequest request) {
        try {
            return ResponseEntity.ok(presetService.updateForDoctor(auth.getName(), id, request));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(java.util.Map.of("message", e.getMessage()));
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(java.util.Map.of("message", e.getMessage()));
        }
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "Delete a Quick Pick item (owner, or admin for hospital-shared items)")
    public ResponseEntity<?> delete(Authentication auth, @PathVariable Long id) {
        try {
            presetService.deleteForDoctor(auth.getName(), id);
            return ResponseEntity.noContent().build();
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(java.util.Map.of("message", e.getMessage()));
        }
    }
}
