package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.service.LabOutsourceWorkflowService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/lab/workflow")
@RequiredArgsConstructor
@Tag(name = "Lab Outsource & Sample Workflow", description = "In-house & outsourced lab routing, sample tracking, dispatch batches, report versioning, critical alerts, and vendor billing")
public class LabWorkflowController {

    private final LabOutsourceWorkflowService workflowService;

    @GetMapping("/summary")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'LAB_STAFF', 'RECEPTIONIST', 'DOCTOR')")
    public ResponseEntity<Map<String, Object>> getSummary() {
        return ResponseEntity.ok(workflowService.getWorkflowSummary());
    }

    @GetMapping("/tests")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'LAB_STAFF', 'RECEPTIONIST', 'DOCTOR')")
    public ResponseEntity<List<Map<String, Object>>> listTests(
            @RequestParam(defaultValue = "ALL") String view,
            @RequestParam(required = false) Long partnerId,
            @RequestParam(required = false) String sampleStatus,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(required = false) Long patientId,
            @RequestParam(required = false) Long appointmentId,
            @RequestParam(required = false) Long admissionId) {
        return ResponseEntity.ok(workflowService.listTests(view, partnerId, sampleStatus, search, startDate, endDate, patientId, appointmentId, admissionId));
    }

    @PatchMapping("/tests/{id}/routing")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'LAB_STAFF', 'RECEPTIONIST')")
    @Operation(summary = "Override routing of a lab test with audit trail and billing sync")
    public ResponseEntity<Map<String, Object>> changeRouting(@PathVariable Long id, @RequestBody Map<String, Object> req) {
        return ResponseEntity.ok(workflowService.changeRouting(id, req));
    }

    // ─── Sample Tracking ──────────────────────────────────────────────────────

    @PostMapping("/tests/{id}/sample-event")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'LAB_STAFF', 'NURSE', 'RECEPTIONIST')")
    public ResponseEntity<Map<String, Object>> recordSampleEvent(@PathVariable Long id, @RequestBody Map<String, Object> req) {
        return ResponseEntity.ok(workflowService.recordSampleEvent(id, req));
    }

    @GetMapping("/tests/{id}/sample-events")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'LAB_STAFF', 'RECEPTIONIST', 'DOCTOR', 'NURSE')")
    public ResponseEntity<List<Map<String, Object>>> listSampleEvents(@PathVariable Long id) {
        return ResponseEntity.ok(workflowService.listSampleEvents(id));
    }

    // ─── Dispatch Batches ─────────────────────────────────────────────────────

    @GetMapping("/batches")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'LAB_STAFF', 'RECEPTIONIST')")
    public ResponseEntity<List<Map<String, Object>>> listBatches(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long partnerId) {
        return ResponseEntity.ok(workflowService.listBatches(status, partnerId));
    }

    @PostMapping("/batches")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'LAB_STAFF')")
    public ResponseEntity<Map<String, Object>> createBatch(@RequestBody Map<String, Object> req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(workflowService.createBatch(req));
    }

    @PostMapping("/batches/{batchId}/dispatch")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'LAB_STAFF')")
    public ResponseEntity<Map<String, Object>> dispatchBatch(@PathVariable Long batchId, @RequestBody Map<String, Object> req) {
        return ResponseEntity.ok(workflowService.dispatchBatch(batchId, req));
    }

    @PostMapping("/batches/{batchId}/acknowledge")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'LAB_STAFF')")
    public ResponseEntity<Map<String, Object>> acknowledgeBatch(@PathVariable Long batchId, @RequestBody Map<String, Object> req) {
        return ResponseEntity.ok(workflowService.acknowledgeBatch(batchId, req));
    }

    // ─── Versioned Reports & Critical Alerts ──────────────────────────────────

    @PostMapping(value = "/tests/{id}/reports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'LAB_STAFF', 'DOCTOR')")
    public ResponseEntity<Map<String, Object>> uploadReportVersion(
            @PathVariable Long id,
            @RequestPart(value = "file", required = false) MultipartFile file,
            @RequestParam(required = false) String sourceType,
            @RequestParam(required = false) String summaryNotes,
            @RequestParam(required = false) String structuredResultsJson,
            @RequestParam(required = false) String externalReportRef,
            @RequestParam(required = false) Boolean isCritical,
            @RequestParam(required = false) String criticalNotes,
            @RequestParam(required = false) String correctionReason) {
        return ResponseEntity.status(HttpStatus.CREATED).body(
                workflowService.createReportVersion(id, file, sourceType, summaryNotes,
                        structuredResultsJson, externalReportRef, isCritical, criticalNotes, correctionReason));
    }

    @GetMapping("/tests/{id}/reports")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'LAB_STAFF', 'RECEPTIONIST', 'DOCTOR')")
    public ResponseEntity<List<Map<String, Object>>> listReportVersions(@PathVariable Long id) {
        return ResponseEntity.ok(workflowService.listReportVersions(id));
    }

    @PostMapping("/tests/{id}/reports/{versionId}/verify")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'LAB_STAFF', 'DOCTOR')")
    public ResponseEntity<Map<String, Object>> verifyReport(@PathVariable Long id, @PathVariable Long versionId) {
        return ResponseEntity.ok(workflowService.verifyReport(id, versionId));
    }

    @PostMapping("/tests/{id}/reports/{versionId}/acknowledge-critical")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'DOCTOR', 'LAB_STAFF')")
    public ResponseEntity<Map<String, Object>> acknowledgeCritical(
            @PathVariable Long id,
            @PathVariable Long versionId,
            @RequestBody(required = false) Map<String, Object> req) {
        return ResponseEntity.ok(workflowService.acknowledgeCritical(id, versionId, req != null ? req : Map.of()));
    }

    // ─── Notifications ────────────────────────────────────────────────────────

    @GetMapping("/notifications")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'LAB_STAFF', 'DOCTOR', 'RECEPTIONIST')")
    public ResponseEntity<List<Map<String, Object>>> listNotifications(
            @RequestParam(defaultValue = "false") boolean mineOnly) {
        return ResponseEntity.ok(workflowService.listNotifications(mineOnly));
    }

    @PostMapping("/notifications/{id}/acknowledge")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'LAB_STAFF', 'DOCTOR', 'RECEPTIONIST')")
    public ResponseEntity<Map<String, Object>> acknowledgeNotification(
            @PathVariable Long id,
            @RequestBody(required = false) Map<String, Object> req) {
        return ResponseEntity.ok(workflowService.acknowledgeNotification(id, req != null ? req : Map.of()));
    }

    // ─── Vendor Billing ───────────────────────────────────────────────────────

    @GetMapping("/vendor-billing/summary")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'LAB_STAFF', 'RECEPTIONIST')")
    public ResponseEntity<Map<String, Object>> getVendorBillingSummary() {
        return ResponseEntity.ok(workflowService.getVendorBillingSummary());
    }

    @GetMapping("/vendor-billing/unbilled")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'LAB_STAFF', 'RECEPTIONIST')")
    public ResponseEntity<List<Map<String, Object>>> listUnbilledVendorTests(
            @RequestParam(required = false) Long partnerId) {
        return ResponseEntity.ok(workflowService.listUnbilledVendorTests(partnerId));
    }

    @GetMapping("/vendor-billing/invoices")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN', 'LAB_STAFF', 'RECEPTIONIST')")
    public ResponseEntity<List<Map<String, Object>>> listVendorInvoices(
            @RequestParam(required = false) Long partnerId,
            @RequestParam(required = false) String status) {
        return ResponseEntity.ok(workflowService.listVendorInvoices(partnerId, status));
    }

    @PostMapping("/vendor-billing/invoices")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<Map<String, Object>> createVendorInvoice(@RequestBody Map<String, Object> req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(workflowService.createVendorInvoice(req));
    }

    @PostMapping("/vendor-billing/invoices/{invoiceId}/payments")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<Map<String, Object>> recordVendorPayment(
            @PathVariable Long invoiceId,
            @RequestBody Map<String, Object> req) {
        return ResponseEntity.ok(workflowService.recordVendorPayment(invoiceId, req));
    }
}
