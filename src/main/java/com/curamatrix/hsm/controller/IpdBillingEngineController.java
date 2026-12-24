package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.service.IpdBillingEngineService;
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
@RequestMapping("/api/ipd-billing")
@RequiredArgsConstructor
@Tag(name = "14B. IPD Billing Engine", description = "Complete IPD billing accounts, bed transfers/swaps/reservations, packages, policy, refunds, clearances, and discharge lifecycle")
public class IpdBillingEngineController {

    private final IpdBillingEngineService engine;

    // ─── Dashboard ───────────────────────────────────────────────────────────

    @GetMapping("/dashboard")
    @PreAuthorize("hasAnyRole('ADMIN', 'RECEPTIONIST', 'DOCTOR', 'NURSE', 'SUPER_ADMIN')")
    @Operation(summary = "IPD billing dashboard KPIs, admitted patients, and recent transactions")
    public ResponseEntity<Map<String, Object>> getDashboard(
            @RequestParam(required = false, defaultValue = "ADMITTED") String status,
            @RequestParam(required = false) String search) {
        return ResponseEntity.ok(engine.getDashboard(status, search));
    }

    // ─── Tariff Policy ───────────────────────────────────────────────────────

    @GetMapping("/policy")
    @PreAuthorize("hasAnyRole('ADMIN', 'RECEPTIONIST', 'DOCTOR', 'SUPER_ADMIN')")
    public ResponseEntity<Map<String, Object>> getPolicy() {
        return ResponseEntity.ok(engine.getPolicy());
    }

    @PutMapping("/policy")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<Map<String, Object>> updatePolicy(@RequestBody Map<String, Object> req) {
        return ResponseEntity.ok(engine.updatePolicy(req));
    }

    // ─── Packages ────────────────────────────────────────────────────────────

    @GetMapping("/packages")
    @PreAuthorize("hasAnyRole('ADMIN', 'RECEPTIONIST', 'DOCTOR', 'SUPER_ADMIN')")
    public ResponseEntity<List<Map<String, Object>>> listPackages(
            @RequestParam(required = false, defaultValue = "false") boolean activeOnly) {
        return ResponseEntity.ok(engine.listPackages(activeOnly));
    }

    @PostMapping("/packages")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<Map<String, Object>> createPackage(@RequestBody Map<String, Object> req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(engine.savePackage(null, req));
    }

    @PutMapping("/packages/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<Map<String, Object>> updatePackage(
            @PathVariable Long id, @RequestBody Map<String, Object> req) {
        return ResponseEntity.ok(engine.savePackage(id, req));
    }

    // ─── Patient IPD Account ─────────────────────────────────────────────────

    @GetMapping("/admissions/{admissionId}/account")
    @PreAuthorize("hasAnyRole('ADMIN', 'RECEPTIONIST', 'DOCTOR', 'NURSE', 'PHARMACIST', 'LAB_STAFF', 'SUPER_ADMIN')")
    public ResponseEntity<Map<String, Object>> getAccount(@PathVariable Long admissionId) {
        return ResponseEntity.ok(engine.getAccount(admissionId));
    }

    // ─── Bed Transfers, Swaps & Cancellation ─────────────────────────────────

    @PostMapping("/admissions/{admissionId}/transfer")
    @PreAuthorize("hasAnyRole('ADMIN', 'RECEPTIONIST', 'DOCTOR')")
    public ResponseEntity<Map<String, Object>> advancedTransfer(
            @PathVariable Long admissionId, @RequestBody Map<String, Object> req) {
        return ResponseEntity.ok(engine.advancedTransfer(admissionId, req));
    }

    @PostMapping("/swap-beds")
    @PreAuthorize("hasAnyRole('ADMIN', 'RECEPTIONIST', 'DOCTOR')")
    public ResponseEntity<Map<String, Object>> swapBeds(@RequestBody Map<String, Object> req) {
        Long a = req.get("admissionIdA") != null ? Long.parseLong(String.valueOf(req.get("admissionIdA"))) : null;
        Long b = req.get("admissionIdB") != null ? Long.parseLong(String.valueOf(req.get("admissionIdB"))) : null;
        String reason = req.get("reason") != null ? String.valueOf(req.get("reason")) : null;
        return ResponseEntity.ok(engine.swapBeds(a, b, reason));
    }

    @PostMapping("/transfers/{transferLogId}/cancel")
    @PreAuthorize("hasAnyRole('ADMIN', 'RECEPTIONIST', 'DOCTOR')")
    public ResponseEntity<Map<String, Object>> cancelTransfer(
            @PathVariable Long transferLogId, @RequestBody(required = false) Map<String, Object> req) {
        String reason = req != null && req.get("reason") != null ? String.valueOf(req.get("reason")) : null;
        return ResponseEntity.ok(engine.cancelTransfer(transferLogId, reason));
    }

    // ─── Charges, Reversals & Diagnostic Sync ────────────────────────────────

    @PostMapping("/admissions/{admissionId}/charges")
    @PreAuthorize("hasAnyRole('ADMIN', 'RECEPTIONIST', 'PHARMACIST', 'LAB_STAFF', 'NURSE', 'DOCTOR')")
    public ResponseEntity<Map<String, Object>> postCharge(
            @PathVariable Long admissionId, @RequestBody Map<String, Object> req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(engine.postCharge(admissionId, req));
    }

    @PostMapping("/admissions/{admissionId}/charges/{itemId}/reverse")
    @PreAuthorize("hasAnyRole('ADMIN', 'RECEPTIONIST')")
    public ResponseEntity<Map<String, Object>> reverseCharge(
            @PathVariable Long admissionId, @PathVariable Long itemId,
            @RequestBody(required = false) Map<String, Object> req) {
        String reason = req != null && req.get("reason") != null ? String.valueOf(req.get("reason")) : null;
        return ResponseEntity.ok(engine.reverseCharge(admissionId, itemId, reason));
    }

    @PostMapping("/admissions/{admissionId}/sync-diagnostics")
    @PreAuthorize("hasAnyRole('ADMIN', 'RECEPTIONIST', 'LAB_STAFF', 'DOCTOR')")
    public ResponseEntity<Map<String, Object>> syncDiagnostics(@PathVariable Long admissionId) {
        return ResponseEntity.ok(engine.syncDiagnosticOrders(admissionId));
    }

    // ─── Deposits, Payments & Refunds ────────────────────────────────────────

    @PostMapping("/admissions/{admissionId}/payments")
    @PreAuthorize("hasAnyRole('ADMIN', 'RECEPTIONIST')")
    public ResponseEntity<Map<String, Object>> recordPayment(
            @PathVariable Long admissionId, @RequestBody Map<String, Object> req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(engine.recordPayment(admissionId, req));
    }

    @PostMapping("/admissions/{admissionId}/refunds")
    @PreAuthorize("hasAnyRole('ADMIN', 'RECEPTIONIST')")
    public ResponseEntity<Map<String, Object>> processRefund(
            @PathVariable Long admissionId, @RequestBody Map<String, Object> req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(engine.processRefund(admissionId, req));
    }

    // ─── Payer / Insurance / Package ─────────────────────────────────────────

    @PutMapping("/admissions/{admissionId}/payer")
    @PreAuthorize("hasAnyRole('ADMIN', 'RECEPTIONIST')")
    public ResponseEntity<Map<String, Object>> updatePayer(
            @PathVariable Long admissionId, @RequestBody Map<String, Object> req) {
        return ResponseEntity.ok(engine.updatePayer(admissionId, req));
    }

    // ─── Discharge & Clearances ──────────────────────────────────────────────

    @PatchMapping("/admissions/{admissionId}/clearances/{department}")
    @PreAuthorize("hasAnyRole('ADMIN', 'RECEPTIONIST', 'DOCTOR', 'NURSE', 'PHARMACIST', 'LAB_STAFF')")
    public ResponseEntity<Map<String, Object>> updateClearance(
            @PathVariable Long admissionId, @PathVariable String department,
            @RequestBody Map<String, Object> req) {
        return ResponseEntity.ok(engine.updateClearance(admissionId, department, req));
    }

    @PostMapping("/admissions/{admissionId}/discharge/initiate")
    @PreAuthorize("hasAnyRole('ADMIN', 'DOCTOR', 'RECEPTIONIST')")
    public ResponseEntity<Map<String, Object>> initiateDischarge(
            @PathVariable Long admissionId, @RequestBody Map<String, Object> req) {
        return ResponseEntity.ok(engine.initiateDischarge(admissionId, req));
    }

    @PostMapping("/admissions/{admissionId}/discharge/cancel")
    @PreAuthorize("hasAnyRole('ADMIN', 'DOCTOR', 'RECEPTIONIST')")
    public ResponseEntity<Map<String, Object>> cancelDischarge(
            @PathVariable Long admissionId, @RequestBody(required = false) Map<String, Object> req) {
        String reason = req != null && req.get("reason") != null ? String.valueOf(req.get("reason")) : null;
        return ResponseEntity.ok(engine.cancelDischarge(admissionId, reason));
    }

    @PostMapping("/admissions/{admissionId}/discharge/confirm-departure")
    @PreAuthorize("hasAnyRole('ADMIN', 'RECEPTIONIST')")
    public ResponseEntity<Map<String, Object>> confirmDeparture(
            @PathVariable Long admissionId, @RequestBody(required = false) Map<String, Object> req) {
        return ResponseEntity.ok(engine.confirmDeparture(admissionId, req != null ? req : Map.of()));
    }
}
