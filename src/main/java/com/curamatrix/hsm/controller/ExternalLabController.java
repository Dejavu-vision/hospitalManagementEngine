package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.service.ExternalLabPartnerService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/lab/external-labs")
@RequiredArgsConstructor
@Tag(name = "External Lab Partners", description = "Manage external laboratory partners, supported test mappings, pricing, TAT, and service routing availability")
public class ExternalLabController {

    private final ExternalLabPartnerService partnerService;

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'LAB_STAFF', 'RECEPTIONIST', 'DOCTOR')")
    public ResponseEntity<List<Map<String, Object>>> listPartners(
            @RequestParam(defaultValue = "false") boolean activeOnly) {
        return ResponseEntity.ok(partnerService.listPartners(activeOnly));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'LAB_STAFF', 'RECEPTIONIST', 'DOCTOR')")
    public ResponseEntity<Map<String, Object>> getPartner(@PathVariable Long id) {
        return ResponseEntity.ok(partnerService.getPartner(id));
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Register a new external laboratory partner")
    public ResponseEntity<Map<String, Object>> createPartner(@RequestBody Map<String, Object> req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(partnerService.savePartner(null, req));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Update an external laboratory partner")
    public ResponseEntity<Map<String, Object>> updatePartner(@PathVariable Long id, @RequestBody Map<String, Object> req) {
        return ResponseEntity.ok(partnerService.savePartner(id, req));
    }

    @PatchMapping("/{id}/status")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<Map<String, Object>> setPartnerStatus(@PathVariable Long id, @RequestParam boolean active) {
        return ResponseEntity.ok(partnerService.setPartnerActive(id, active));
    }

    // ─── Test Mappings ────────────────────────────────────────────────────────

    @GetMapping("/{partnerId}/mappings")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'LAB_STAFF', 'RECEPTIONIST', 'DOCTOR')")
    public ResponseEntity<List<Map<String, Object>>> listPartnerMappings(@PathVariable Long partnerId) {
        return ResponseEntity.ok(partnerService.listMappingsByPartner(partnerId));
    }

    @GetMapping("/by-service/{labServiceId}/mappings")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'LAB_STAFF', 'RECEPTIONIST', 'DOCTOR')")
    public ResponseEntity<List<Map<String, Object>>> listServiceMappings(@PathVariable Long labServiceId) {
        return ResponseEntity.ok(partnerService.listMappingsByService(labServiceId));
    }

    @PostMapping("/{partnerId}/mappings")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<Map<String, Object>> createMapping(@PathVariable Long partnerId, @RequestBody Map<String, Object> req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(partnerService.saveMapping(partnerId, null, req));
    }

    @PutMapping("/{partnerId}/mappings/{mappingId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<Map<String, Object>> updateMapping(
            @PathVariable Long partnerId,
            @PathVariable Long mappingId,
            @RequestBody Map<String, Object> req) {
        return ResponseEntity.ok(partnerService.saveMapping(partnerId, mappingId, req));
    }

    @DeleteMapping("/mappings/{mappingId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<Void> deleteMapping(@PathVariable Long mappingId) {
        partnerService.deleteMapping(mappingId);
        return ResponseEntity.noContent().build();
    }

    @PatchMapping("/services/{labServiceId}/availability")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'LAB_STAFF')")
    @Operation(summary = "Configure a lab service as IN_HOUSE, OUTSOURCED, or TEMPORARILY_UNAVAILABLE")
    public ResponseEntity<Map<String, Object>> updateServiceAvailability(
            @PathVariable Long labServiceId,
            @RequestBody Map<String, Object> req) {
        return ResponseEntity.ok(partnerService.updateServiceAvailability(labServiceId, req));
    }
}
