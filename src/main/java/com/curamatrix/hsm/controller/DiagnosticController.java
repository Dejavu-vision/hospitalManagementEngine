package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.entity.DiagnosticStudyFile;
import com.curamatrix.hsm.enums.DiagnosticDomain;
import com.curamatrix.hsm.enums.DiagnosticOrderStatus;
import com.curamatrix.hsm.service.DiagnosticServiceManager;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/diagnostics")
@RequiredArgsConstructor
@Tag(name = "Diagnostic Services", description = "Radiology & Imaging and Other Diagnostics catalogue, orders, study uploads (including DICOM metadata), reporting, and audit history")
public class DiagnosticController {

    private final DiagnosticServiceManager diagnosticService;

    // ─── Categories & Standard Taxonomy ──────────────────────────────────────

    @GetMapping("/categories")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'DOCTOR', 'RECEPTIONIST', 'LAB_STAFF', 'NURSE')")
    public ResponseEntity<List<Map<String, Object>>> listCategories(
            @RequestParam(required = false) DiagnosticDomain domain) {
        return ResponseEntity.ok(diagnosticService.listCategories(domain));
    }

    @PostMapping("/categories")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<Map<String, Object>> createCategory(@RequestBody Map<String, Object> req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(diagnosticService.createCategory(req));
    }

    @PostMapping("/catalogue/seed-taxonomy")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Seed Standard Radiology & Other Diagnostics Modalities",
            description = "Creates standard category hierarchy and modalities with price 0 for hospital-specific configuration.")
    public ResponseEntity<Map<String, Object>> seedTaxonomy() {
        return ResponseEntity.ok(diagnosticService.seedStandardTaxonomy());
    }

    // ─── Services CRUD ───────────────────────────────────────────────────────

    @GetMapping("/services")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'DOCTOR', 'RECEPTIONIST', 'LAB_STAFF', 'NURSE')")
    public ResponseEntity<List<Map<String, Object>>> listServices(
            @RequestParam(required = false) DiagnosticDomain domain,
            @RequestParam(required = false) Boolean activeOnly,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) String categoryCode) {
        return ResponseEntity.ok(diagnosticService.listServices(domain, activeOnly, search, categoryId, categoryCode));
    }

    @PostMapping("/services")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<Map<String, Object>> createService(@RequestBody Map<String, Object> req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(diagnosticService.saveService(null, req));
    }

    @PutMapping("/services/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<Map<String, Object>> updateService(
            @PathVariable Long id,
            @RequestBody Map<String, Object> req) {
        return ResponseEntity.ok(diagnosticService.saveService(id, req));
    }

    @PatchMapping("/services/{id}/status")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<Map<String, Object>> setServiceStatus(
            @PathVariable Long id,
            @RequestParam boolean active) {
        return ResponseEntity.ok(diagnosticService.setServiceActive(id, active));
    }

    @PatchMapping("/services/bulk-status")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Bulk activate or deactivate diagnostic services")
    public ResponseEntity<Map<String, Object>> bulkSetServiceStatus(@RequestBody Map<String, Object> req) {
        @SuppressWarnings("unchecked")
        List<Object> rawIds = req.get("ids") instanceof List<?> l ? (List<Object>) l : List.of();
        List<Long> ids = rawIds.stream()
                .filter(v -> v != null && !String.valueOf(v).isBlank())
                .map(v -> Long.parseLong(String.valueOf(v).trim()))
                .toList();
        boolean active = Boolean.TRUE.equals(req.get("active"));
        return ResponseEntity.ok(diagnosticService.bulkSetServiceActive(ids, active));
    }

    @DeleteMapping("/services/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Permanently delete a diagnostic service if not referenced in orders")
    public ResponseEntity<Void> deleteService(@PathVariable Long id) {
        diagnosticService.deleteService(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/services/bulk-delete")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Bulk delete unreferenced diagnostic services")
    public ResponseEntity<Map<String, Object>> bulkDeleteServices(@RequestBody Map<String, Object> req) {
        @SuppressWarnings("unchecked")
        List<Object> rawIds = req.get("ids") instanceof List<?> l ? (List<Object>) l : List.of();
        List<Long> ids = rawIds.stream()
                .filter(v -> v != null && !String.valueOf(v).isBlank())
                .map(v -> Long.parseLong(String.valueOf(v).trim()))
                .toList();
        return ResponseEntity.ok(diagnosticService.bulkDeleteServices(ids));
    }

    @PatchMapping("/services/bulk-update")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Bulk edit price, status, category, TAT, DICOM, and instructions for diagnostic services")
    public ResponseEntity<Map<String, Object>> bulkUpdateServices(@RequestBody Map<String, Object> req) {
        return ResponseEntity.ok(diagnosticService.bulkUpdateServices(req));
    }

    @PostMapping("/services/bulk-import")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Bulk import diagnostic services from Excel/CSV rows")
    public ResponseEntity<Map<String, Object>> bulkImportServices(@RequestBody Map<String, Object> req) {
        return ResponseEntity.ok(diagnosticService.bulkImportServices(req));
    }

    // ─── Diagnostic Orders ───────────────────────────────────────────────────

    @PostMapping("/orders/batch")
    @PreAuthorize("hasAnyRole('DOCTOR', 'RECEPTIONIST', 'ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<List<Map<String, Object>>> createOrdersBatch(@RequestBody Map<String, Object> req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(diagnosticService.createOrdersBatch(req));
    }

    @GetMapping("/orders")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'DOCTOR', 'RECEPTIONIST', 'LAB_STAFF', 'NURSE')")
    public ResponseEntity<List<Map<String, Object>>> listOrders(
            @RequestParam(required = false) DiagnosticDomain domain,
            @RequestParam(required = false) DiagnosticOrderStatus status,
            @RequestParam(required = false) Long patientId,
            @RequestParam(required = false) Long appointmentId,
            @RequestParam(required = false) Long admissionId) {
        return ResponseEntity.ok(diagnosticService.listOrders(domain, status, patientId, appointmentId, admissionId));
    }

    @PatchMapping("/orders/{id}/status")
    @PreAuthorize("hasAnyRole('DOCTOR', 'LAB_STAFF', 'ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<Map<String, Object>> updateOrderStatus(
            @PathVariable Long id,
            @RequestParam String status,
            @RequestParam(required = false) String reason) {
        return ResponseEntity.ok(diagnosticService.updateOrderStatus(id, status, reason));
    }

    @PatchMapping("/orders/{id}/fulfillment")
    @PreAuthorize("hasAnyRole('LAB_STAFF', 'RECEPTIONIST', 'ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Update order fulfillment type (IN_HOUSE, OUTSOURCED, EXTERNAL)")
    public ResponseEntity<Map<String, Object>> updateOrderFulfillment(
            @PathVariable Long id,
            @RequestBody Map<String, Object> req) {
        return ResponseEntity.ok(diagnosticService.updateOrderFulfillment(id, req));
    }

    @PostMapping("/orders/{id}/collect-payment")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Collect payment for a diagnostic order and create/update a Billing invoice & Payment receipt")
    public ResponseEntity<Map<String, Object>> collectOrderPayment(
            @PathVariable Long id,
            @RequestBody Map<String, Object> req) {
        return ResponseEntity.ok(diagnosticService.collectOrderPayment(id, req));
    }

    // ─── Study Files Upload & Secure Retrieval ───────────────────────────────

    @PostMapping(value = "/orders/{orderId}/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('LAB_STAFF', 'DOCTOR', 'ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<Map<String, Object>> uploadFile(
            @PathVariable Long orderId,
            @RequestPart("file") MultipartFile file,
            @RequestParam(required = false) String fileKind,
            @RequestParam(required = false) String studyInstanceUid,
            @RequestParam(required = false) String seriesInstanceUid,
            @RequestParam(required = false) String sopInstanceUid,
            @RequestParam(required = false) String modality,
            @RequestParam(required = false) String seriesDescription,
            @RequestParam(required = false) Integer instanceNumber) {
        return ResponseEntity.status(HttpStatus.CREATED).body(
                diagnosticService.uploadStudyFile(orderId, file, fileKind,
                        studyInstanceUid, seriesInstanceUid, sopInstanceUid,
                        modality, seriesDescription, instanceNumber));
    }

    @GetMapping("/orders/{orderId}/files")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'DOCTOR', 'RECEPTIONIST', 'LAB_STAFF', 'NURSE')")
    public ResponseEntity<List<Map<String, Object>>> listOrderFiles(@PathVariable Long orderId) {
        return ResponseEntity.ok(diagnosticService.listOrderFiles(orderId));
    }

    @GetMapping("/files/{fileId}/content")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'DOCTOR', 'RECEPTIONIST', 'LAB_STAFF', 'NURSE')")
    public ResponseEntity<Resource> getFileContent(
            @PathVariable Long fileId,
            @RequestParam(defaultValue = "false") boolean download) {
        DiagnosticStudyFile meta = diagnosticService.getFileEntity(fileId);
        Resource res = diagnosticService.loadFileResource(meta);
        String disp = (download || "DICOM".equals(meta.getFileKind()) ? "attachment" : "inline")
                + "; filename=\"" + meta.getOriginalFileName().replace("\"", "") + "\"";
        MediaType mt;
        try { mt = MediaType.parseMediaType(meta.getMimeType()); }
        catch (Exception e) { mt = MediaType.APPLICATION_OCTET_STREAM; }
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disp)
                .contentType(mt)
                .body(res);
    }

    @DeleteMapping("/files/{fileId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'DOCTOR', 'LAB_STAFF')")
    public ResponseEntity<Void> deleteFile(@PathVariable Long fileId) {
        diagnosticService.deleteFile(fileId);
        return ResponseEntity.noContent().build();
    }

    // ─── Radiology & Diagnostic Reporting ────────────────────────────────────

    @PostMapping("/orders/{orderId}/reports")
    @PreAuthorize("hasAnyRole('DOCTOR', 'ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<Map<String, Object>> saveReport(
            @PathVariable Long orderId,
            @RequestBody Map<String, Object> req) {
        return ResponseEntity.ok(diagnosticService.saveReport(orderId, req));
    }

    @GetMapping("/orders/{orderId}/reports")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'DOCTOR', 'LAB_STAFF', 'NURSE', 'RECEPTIONIST')")
    public ResponseEntity<List<Map<String, Object>>> listReports(@PathVariable Long orderId) {
        return ResponseEntity.ok(diagnosticService.listOrderReports(orderId));
    }

    // ─── Audit Logs ──────────────────────────────────────────────────────────

    @GetMapping("/audit-logs")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<List<Map<String, Object>>> listAuditLogs() {
        return ResponseEntity.ok(diagnosticService.listAuditLogs());
    }
}
