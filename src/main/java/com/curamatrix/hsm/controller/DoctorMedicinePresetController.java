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
@Tag(name = "Doctor Medicine Bookmarks", description = "Personal quick-access medicine bookmarks and default dosage presets per doctor")
public class DoctorMedicinePresetController {

    private final DoctorMedicinePresetService presetService;

    @GetMapping
    @Operation(summary = "List my saved medicine bookmarks & default dosages")
    public ResponseEntity<List<DoctorMedicinePresetResponse>> list(Authentication auth) {
        return ResponseEntity.ok(presetService.listForDoctor(auth.getName()));
    }

    @PostMapping
    @Operation(summary = "Save or update a bookmarked medicine with default dosage, timing, days, and instructions")
    public ResponseEntity<DoctorMedicinePresetResponse> save(
            Authentication auth,
            @Valid @RequestBody DoctorMedicinePresetRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(presetService.upsertForDoctor(auth.getName(), request));
    }

    @PutMapping("/{id}")
    @Operation(summary = "Update an existing medicine bookmark")
    public ResponseEntity<DoctorMedicinePresetResponse> update(
            Authentication auth,
            @PathVariable Long id,
            @Valid @RequestBody DoctorMedicinePresetRequest request) {
        return ResponseEntity.ok(presetService.updateForDoctor(auth.getName(), id, request));
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "Delete a saved medicine bookmark")
    public ResponseEntity<Void> delete(Authentication auth, @PathVariable Long id) {
        presetService.deleteForDoctor(auth.getName(), id);
        return ResponseEntity.noContent().build();
    }
}
