package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.request.UnifiedRegistrationRequest;
import com.curamatrix.hsm.dto.response.BookingContextResponse;
import com.curamatrix.hsm.dto.response.CasePaperResponse;
import com.curamatrix.hsm.dto.response.UnifiedRegistrationResponse;
import com.curamatrix.hsm.service.ReceptionDeskService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@Slf4j
@RestController
@RequestMapping("/api/reception")
@RequiredArgsConstructor
public class ReceptionDeskController {

    private final ReceptionDeskService receptionDeskService;

    @GetMapping({"/booking-context", "/booking-context/{patientId}"})
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN')")
    public ResponseEntity<BookingContextResponse> getBookingContext(
            @PathVariable(required = false) Long patientId) {
        log.info("Fetching booking context for patient: {}", patientId);
        BookingContextResponse response = receptionDeskService.getBookingContext(patientId);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/case-paper/{patientId}")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN')")
    public ResponseEntity<CasePaperResponse> createCasePaper(
            @PathVariable Long patientId,
            @RequestParam(required = false) String paymentMethod) {
        log.info("Creating case paper for patient: {}", patientId);
        CasePaperResponse response = receptionDeskService.createCasePaper(patientId, paymentMethod);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    /**
     * Deactivates the active case paper for a patient.
     * Maps to the frontend ENDPOINTS.RECEPTION.DELETE_CASE_PAPER(patientId).
     * DELETE /api/case-paper/patient/{patientId}
     */
    @DeleteMapping("/case-paper/patient/{patientId}")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN')")
    public ResponseEntity<Void> deleteCasePaper(@PathVariable Long patientId) {
        log.info("Deactivating case paper for patient: {}", patientId);
        receptionDeskService.deleteCasePaper(patientId, TenantContext.getTenantId());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/unified-registration")
    @PreAuthorize("hasAnyRole('RECEPTIONIST', 'ADMIN')")
    public ResponseEntity<UnifiedRegistrationResponse> unifiedRegistration(
            @Valid @RequestBody UnifiedRegistrationRequest request) {
        log.info("Executing unified registration/billing flow");
        UnifiedRegistrationResponse response = receptionDeskService.unifiedRegistration(request);
        return ResponseEntity.ok(response);
    }
}
