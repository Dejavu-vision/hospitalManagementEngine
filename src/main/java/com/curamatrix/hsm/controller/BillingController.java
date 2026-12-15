package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.config.CacheConfig;
import com.curamatrix.hsm.dto.request.AddBillingItemRequest;
import com.curamatrix.hsm.dto.request.CollectPaymentRequest;
import com.curamatrix.hsm.dto.response.BillingResponse;
import com.curamatrix.hsm.dto.response.BillingSummaryResponse;
import com.curamatrix.hsm.entity.Billing;
import com.curamatrix.hsm.entity.HospitalService;
import com.curamatrix.hsm.entity.Patient;
import com.curamatrix.hsm.repository.HospitalServiceRepository;
import com.curamatrix.hsm.repository.PatientRepository;
import com.curamatrix.hsm.service.BillingService;
import com.curamatrix.hsm.context.TenantContext;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/billing")
@PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN', 'DOCTOR', 'LAB_STAFF', 'SUPER_ADMIN')")
@RequiredArgsConstructor
public class BillingController {

    private final BillingService billingService;
    private final HospitalServiceRepository hospitalServiceRepository;
    private final PatientRepository patientRepository;

    // ─── Dashboard Summary ───────────────────────────────────────────────────

    @GetMapping("/dashboard")
    public ResponseEntity<BillingSummaryResponse> getDashboardSummary() {
        return ResponseEntity.ok(billingService.getDashboardSummary(TenantContext.getTenantId()));
    }

    // ─── Invoice Endpoints ───────────────────────────────────────────────────

    @GetMapping("/invoices")
    public ResponseEntity<List<BillingResponse>> getAllInvoices(
            @RequestParam(required = false, defaultValue = "ALL") String status) {
        return ResponseEntity.ok(billingService.getAllInvoices(TenantContext.getTenantId(), status));
    }

    @GetMapping("/invoices/{id}")
    public ResponseEntity<BillingResponse> getInvoiceById(@PathVariable Long id) {
        return ResponseEntity.ok(billingService.getInvoiceById(id, TenantContext.getTenantId()));
    }

    @GetMapping("/invoices/patient/{patientId}")
    public ResponseEntity<List<BillingResponse>> getPatientInvoices(@PathVariable Long patientId) {
        return ResponseEntity.ok(billingService.getPatientInvoices(patientId, TenantContext.getTenantId()));
    }

    @PostMapping("/invoices/patient/{patientId}")
    public ResponseEntity<BillingResponse> createPatientInvoice(@PathVariable Long patientId) {
        return ResponseEntity.ok(billingService.createPatientInvoice(patientId, TenantContext.getTenantId()));
    }

    @PostMapping("/invoices/{id}/cancel")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<BillingResponse> cancelInvoice(
            @PathVariable Long id,
            @RequestBody(required = false) Map<String, String> body,
            java.security.Principal principal) {
        String reason = body != null ? body.get("reason") : null;
        String cancelledBy = principal != null ? principal.getName() : "Unknown User";
        return ResponseEntity.ok(billingService.cancelInvoice(id, reason, cancelledBy, TenantContext.getTenantId()));
    }

    @PostMapping("/invoices/{id}/revert-cancel")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<BillingResponse> revertCancelInvoice(@PathVariable Long id) {
        return ResponseEntity.ok(billingService.revertCancelInvoice(id, TenantContext.getTenantId()));
    }

    // ─── Payment Collection ──────────────────────────────────────────────────

    @PostMapping("/invoices/{id}/collect-payment")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<BillingResponse> collectPayment(
            @PathVariable Long id,
            @Valid @RequestBody CollectPaymentRequest request) {
        return ResponseEntity.ok(billingService.collectPayment(id, request, TenantContext.getTenantId()));
    }

    // ─── Legacy Pay (backward compatibility) ─────────────────────────────────

    @PutMapping("/invoices/{id}/pay")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<Void> markAsPaid(@PathVariable Long id) {
        billingService.markAsPaid(id, TenantContext.getTenantId());
        return ResponseEntity.noContent().build();
    }

    // ─── Add Item ────────────────────────────────────────────────────────────

    @PostMapping("/invoices/{id}/items")
    public ResponseEntity<BillingResponse> addBillingItem(
            @PathVariable Long id,
            @Valid @RequestBody AddBillingItemRequest request) {
        return ResponseEntity.ok(billingService.addBillingItem(id, request, TenantContext.getTenantId()));
    }

    @PutMapping("/invoices/{id}/items/{itemId}/amount")
    public ResponseEntity<BillingResponse> updateBillingItemAmount(
            @PathVariable Long id,
            @PathVariable Long itemId,
            @Valid @RequestBody com.curamatrix.hsm.dto.request.UpdateBillingItemAmountRequest request) {
        return ResponseEntity.ok(billingService.updateBillingItemAmount(id, itemId, request, TenantContext.getTenantId()));
    }

    @DeleteMapping("/invoices/{id}/items/{itemId}")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<BillingResponse> deleteBillingItem(
            @PathVariable Long id,
            @PathVariable Long itemId) {
        return ResponseEntity.ok(billingService.deleteBillingItem(id, itemId, TenantContext.getTenantId()));
    }

    // ─── Discount ────────────────────────────────────────────────────────────

    @PatchMapping("/invoices/{id}/discount")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN', 'SUPER_ADMIN')")
    public ResponseEntity<BillingResponse> applyDiscount(
            @PathVariable Long id,
            @RequestBody Map<String, Object> body,
            java.security.Principal principal) {
        BigDecimal discount = body.get("discount") != null
                ? new java.math.BigDecimal(body.get("discount").toString())
                : BigDecimal.ZERO;
        String appliedBy = principal != null ? principal.getName() : null;
        return ResponseEntity.ok(billingService.applyDiscount(id, discount, TenantContext.getTenantId(), appliedBy));
    }

    // ─── Registration / Case Paper Billing ───────────────────────────────────

    @PostMapping("/register/{patientId}")
    @org.springframework.transaction.annotation.Transactional
    public ResponseEntity<BillingResponse> createRegistrationBilling(
            @PathVariable Long patientId,
            @RequestBody(required = false) Map<String, String> body) {
        Long tenantId = TenantContext.getTenantId();
        Patient patient = patientRepository.findByIdAndTenantId(patientId, tenantId)
                .orElseThrow(() -> new RuntimeException("Patient not found"));
        String paymentMethod = body != null ? body.get("paymentMethod") : null;
        Billing billing = billingService.createRegistrationBilling(patient, tenantId, paymentMethod);
        return ResponseEntity.ok(billingService.mapToResponse(billing));
    }

    @GetMapping("/registration-status/{patientId}")
    public ResponseEntity<Boolean> checkRegistration(@PathVariable Long patientId) {
        return ResponseEntity.ok(billingService.isRegistrationValid(patientId, TenantContext.getTenantId()));
    }

    // ─── Hospital Service Management (Admin) ─────────────────────────────────

    @GetMapping("/services")
    public ResponseEntity<List<HospitalService>> getServices() {
        return ResponseEntity.ok(hospitalServiceRepository.findAllByTenantIdAndActiveTrue(TenantContext.getTenantId()));
    }

    @PutMapping("/services/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    @org.springframework.cache.annotation.CacheEvict(cacheNames = CacheConfig.CACHE_HOSPITAL_SERVICES, allEntries = true)
    public ResponseEntity<HospitalService> updateService(@PathVariable Long id, @RequestBody HospitalService serviceData) {
        HospitalService service = hospitalServiceRepository.findByIdAndTenantId(id, TenantContext.getTenantId())
                .orElseThrow(() -> new RuntimeException("Service not found"));

        service.setPrice(serviceData.getPrice());
        service.setServiceName(serviceData.getServiceName());
        service.setDescription(serviceData.getDescription());
        service.setValidityPeriodDays(serviceData.getValidityPeriodDays());

        return ResponseEntity.ok(hospitalServiceRepository.save(service));
    }

    // ─── Phase 3: Insurance Split Calculation ───────────────────────

    /**
     * Triggers the insurance split calculation for an invoice.
     * Called from the Billing/TPA screen after policy is confirmed.
     * POST /api/billing/invoices/{id}/insurance-split?policyId=123
     */
    @PostMapping("/invoices/{id}/insurance-split")
    public ResponseEntity<BillingResponse> calculateInsuranceSplit(
            @PathVariable Long id,
            @RequestParam Long policyId) {
        return ResponseEntity.ok(billingService.calculateInsuranceSplit(id, policyId, TenantContext.getTenantId()));
    }
}
