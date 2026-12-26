package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.dto.MedicineSearchDto;
import com.curamatrix.hsm.dto.request.MedicineRequest;
import com.curamatrix.hsm.dto.request.MedicineResolutionRequest;
import com.curamatrix.hsm.dto.response.MedicineResolutionResponse;
import com.curamatrix.hsm.dto.response.MedicineResponse;
import com.curamatrix.hsm.dto.response.VoiceRxResponse;
import com.curamatrix.hsm.entity.MedicineAuditLog;
import com.curamatrix.hsm.service.MedicineService;
import com.curamatrix.hsm.service.VoiceRxService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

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
    private final VoiceRxService voiceRxService;

    @PostMapping(value = "/voice-rx", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('DOCTOR', 'ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Parse Multilingual Voice Prescription",
               description = "Transcribes and extracts structured prescriptions from English, Hindi, Kannada, or mixed-language audio and matches against the hospital medicine catalogue.")
    public ResponseEntity<?> parseVoiceRx(
            @RequestParam("audio") MultipartFile audio,
            @RequestParam(value = "languageHint", required = false, defaultValue = "en-hi-kn") String languageHint) {
        try {
            VoiceRxResponse response = voiceRxService.parseVoiceRx(audio, languageHint);
            return ResponseEntity.ok(response);
        } catch (VoiceRxService.AiNotConfiguredException ex) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                    "error", "AI_NOT_CONFIGURED",
                    "message", ex.getMessage()
            ));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "INVALID_AUDIO",
                    "message", ex.getMessage()
            ));
        } catch (Exception ex) {
            log.warn("Voice Rx processing failed: {}", ex.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of(
                    "error", "VOICE_RX_FAILED",
                    "message", ex.getMessage() != null ? ex.getMessage() : "Unable to process voice prescription."
            ));
        }
    }

    @PostMapping("/resolve-dictated")
    @PreAuthorize("hasAnyRole('DOCTOR', 'ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Resolve Dictated Medicines Against Hospital Catalogue",
               description = "Strictly matches dictated medicine names against the authenticated hospital's active catalogue using name, brand, generic name, composition, strength, form, and approved aliases. Never guesses; returns AMBIGUOUS with candidates when multiple match.")
    public ResponseEntity<MedicineResolutionResponse> resolveDictatedMedicines(
            @RequestBody MedicineResolutionRequest request) {
        return ResponseEntity.ok(medicineService.resolveDictatedMedicines(
                request != null ? request.getItems() : List.of()));
    }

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

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Permanently delete a hospital medicine if not referenced in prescriptions")
    public ResponseEntity<Void> deleteMedicine(@PathVariable Long id) {
        medicineService.deleteMedicine(id);
        return ResponseEntity.noContent().build();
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
